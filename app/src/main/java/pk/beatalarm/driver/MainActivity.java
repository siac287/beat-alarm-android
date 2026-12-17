package pk.beatalarm.driver;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int GREEN = 0xFF0A7A3D, DARK = 0xFF075C2D, RED = 0xFFC0392B, RED2 = 0xFF7D1D14, GREY = 0xFF5D6B63;

    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private LinearLayout root;

    // setup screen
    private Spinner spinner;
    private TextView msg;
    private EditText urlField;
    private Button retry;
    private int[] ids = new int[0];

    // main screen
    private TextView hdr, gps, big, subT, ib, sp, ls;
    private LinearLayout panel;
    private BeatView map;
    private boolean blinkOn;
    private final Runnable blink = new Runnable() {
        @Override public void run() {
            if (panel == null || !"out".equals(TrackService.status)) return;
            blinkOn = !blinkOn;
            panel.setBackgroundColor(blinkOn ? RED2 : RED);
            main.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("beat", MODE_PRIVATE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        setContentView(root);
        if (prefs.getBoolean("running", false) && prefs.getInt("id", 0) != 0) {
            TrackService.start(this, prefs.getInt("id", 0), prefs.getString("server", ""));   // make sure it is running
            showMain();
        } else showSetup();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (map != null) { TrackService.listener = this::refresh; refresh(); }
    }

    @Override
    protected void onPause() {
        super.onPause();
        TrackService.listener = null;
    }

    // ------------------------------------------------------------------ setup screen
    private void showSetup() {
        TrackService.listener = null;
        map = null; panel = null;
        root.removeAllViews();
        root.setBackgroundColor(DARK);
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(24), dp(24), dp(24), dp(24));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        root.addView(icon, new LinearLayout.LayoutParams(dp(96), dp(96)));
        TextView title = tv("بیٹ الارم", 28, Color.WHITE, true);
        title.setOnLongClickListener(v -> { urlField.setVisibility(View.VISIBLE); return true; });
        root.addView(title);
        root.addView(tv("اپنا رکشہ منتخب کریں", 18, Color.WHITE, false));

        spinner = new Spinner(this);
        LinearLayout box = new LinearLayout(this);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setCornerRadius(dp(14));
        box.setBackground(g);
        box.setPadding(dp(10), dp(6), dp(10), dp(6));
        box.addView(spinner, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(14);
        root.addView(box, bp);

        urlField = new EditText(this);
        urlField.setHint("Server link: https://...");
        urlField.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        urlField.setTextColor(Color.WHITE);
        urlField.setHintTextColor(0xAAFFFFFF);
        String saved = prefs.getString("server", "");
        String def = getString(R.string.default_server_url);
        boolean noDefault = def.contains("YOUR-APP") || def.trim().isEmpty();
        urlField.setText(!saved.isEmpty() ? saved : (noDefault ? "" : def));
        urlField.setVisibility(noDefault ? View.VISIBLE : View.GONE);
        root.addView(urlField, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button go = btn("شروع کریں", 0xFFFFFFFF, GREEN);
        go.setOnClickListener(v -> onStartClicked());
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        gp.topMargin = dp(14);
        root.addView(go, gp);

        msg = tv("رکشوں کی فہرست آ رہی ہے…", 15, Color.WHITE, false);
        root.addView(msg);
        retry = btn("دوبارہ کوشش کریں", 0x33FFFFFF, Color.WHITE);
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> loadList());
        root.addView(retry);
        root.addView(tv("ڈیوٹی کے دوران ایپ چلتی رہتی ہے۔ موبائل کی لوکیشن (GPS) اور انٹرنیٹ آن رکھیں۔", 14, 0xCCFFFFFF, false));
        loadList();
    }

    private String server() {
        String s = urlField.getText().toString().trim();
        if (s.isEmpty() || s.contains("YOUR-APP")) s = getString(R.string.default_server_url).trim();
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private void loadList() {
        final String srv = server();
        msg.setText("رکشوں کی فہرست آ رہی ہے… (سرور سویا ہو تو ایک منٹ لگ سکتا ہے)");
        retry.setVisibility(View.GONE);
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(srv + "/api/driver/list").openConnection();
                c.setConnectTimeout(40000); c.setReadTimeout(60000);
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                    String line; while ((line = r.readLine()) != null) sb.append(line);
                } finally { c.disconnect(); }
                JSONArray a = new JSONArray(sb.toString());
                final int[] ii = new int[a.length()];
                final List<String> ll = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    ii[i] = o.getInt("id");
                    ll.add(o.getString("name") + " · " + o.optString("beat", ""));
                }
                main.post(() -> {
                    if (spinner == null) return;
                    ids = ii;
                    spinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, ll));
                    int saved = prefs.getInt("id", 0);
                    for (int i = 0; i < ii.length; i++) if (ii[i] == saved) spinner.setSelection(i);
                    msg.setText(ll.size() + " رکشے ملے — اپنا رکشہ چنیں");
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (msg == null) return;
                    msg.setText("سرور سے رابطہ نہیں ہو رہا — انٹرنیٹ اور سرور کا لنک چیک کریں، پھر دوبارہ کوشش کریں");
                    retry.setVisibility(View.VISIBLE);
                    urlField.setVisibility(View.VISIBLE);
                });
            }
        }).start();
    }

    private void onStartClicked() {
        if (ids.length == 0) { msg.setText("پہلے رکشوں کی فہرست آنے دیں"); return; }
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (need.isEmpty()) begin(); else requestPermissions(need.toArray(new String[0]), 100);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != 100) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) begin();
        else {
            msg.setText("لوکیشن کی اجازت کے بغیر الارم نہیں چل سکتا۔ سیٹنگ میں جا کر اس ایپ کو لوکیشن کی اجازت دیں۔");
            retry.setText("سیٹنگ کھولیں");
            retry.setVisibility(View.VISIBLE);
            retry.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));
        }
    }

    private void begin() {
        int id = ids[spinner.getSelectedItemPosition()];
        TrackService.start(this, id, server());
        showMain();
        if (Build.VERSION.SDK_INT >= 23 && !prefs.getBoolean("askedBattery", false)) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
                prefs.edit().putBoolean("askedBattery", true).apply();
                new AlertDialog.Builder(this)
                        .setTitle("بیٹری کی اجازت")
                        .setMessage("الارم ہر وقت چلتا رہے، اس کے لیے اگلی سکرین پر \"Allow / اجازت دیں\" دبائیں تاکہ فون بیٹری بچانے کے لیے اس ایپ کو بند نہ کرے۔")
                        .setPositiveButton("ٹھیک ہے", (d, w) -> {
                            try { startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))); }
                            catch (Exception ignored) { }
                        })
                        .setNegativeButton("بعد میں", null).show();
            }
        }
    }

    // ------------------------------------------------------------------ main screen
    private void showMain() {
        spinner = null; msg = null; retry = null;
        root.removeAllViews();
        root.setBackgroundColor(0xFF16231B);
        root.setGravity(Gravity.TOP);
        root.setPadding(0, 0, 0, 0);

        hdr = tv("", 15, Color.WHITE, true);
        hdr.setBackgroundColor(0x66000000);
        hdr.setPadding(dp(12), dp(28), dp(12), dp(6));
        root.addView(hdr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        gps = tv("", 13, Color.WHITE, false);
        gps.setBackgroundColor(0x66000000);
        gps.setPadding(dp(12), 0, dp(12), dp(6));
        root.addView(gps, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(14), dp(16), dp(14), dp(16));
        big = tv("", 28, Color.WHITE, true);
        subT = tv("", 16, 0xEEFFFFFF, false);
        panel.addView(big);
        panel.addView(subT);
        root.addView(panel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        map = new BeatView(this);
        root.addView(map, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(tv("🔵 آپ کا فون   🟠 رکشہ ٹریکر   ہرا حصہ = آپ کی بیٹ", 12, 0xCCFFFFFF, false));

        LinearLayout ft = new LinearLayout(this);
        ft.setBackgroundColor(0xFF16231B);
        ib = foot(ft, "آج بیٹ میں");
        sp = foot(ft, "رفتار");
        ls = foot(ft, "آخری سگنل");
        root.addView(ft, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setPadding(dp(8), dp(4), dp(8), dp(10));
        Button test = btn("🔊 الارم چیک کریں", 0x33FFFFFF, Color.WHITE);
        test.setOnClickListener(v -> TrackService.test(this));
        Button stop = btn("رکشہ تبدیل / بند کریں", 0x33FFFFFF, Color.WHITE);
        stop.setOnClickListener(v -> new AlertDialog.Builder(this).setMessage("ٹریکنگ اور الارم بند کر کے رکشہ تبدیل کریں؟")
                .setPositiveButton("ہاں", (d, w) -> { TrackService.stop(this); showSetup(); }).setNegativeButton("نہیں", null).show());
        bar.addView(test, new LinearLayout.LayoutParams(0, dp(48), 1f));
        bar.addView(stop, new LinearLayout.LayoutParams(0, dp(48), 1f));
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TrackService.listener = this::refresh;
        refresh();
    }

    private TextView foot(LinearLayout parent, String label) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setPadding(0, dp(6), 0, dp(6));
        c.addView(tv(label, 12, 0xCCFFFFFF, false));
        TextView v = tv("–", 18, Color.WHITE, true);
        c.addView(v);
        parent.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return v;
    }

    private void refresh() {
        if (panel == null) return;
        String st = TrackService.status;
        hdr.setText(TrackService.name + (TrackService.beat.isEmpty() ? "" : " · " + TrackService.beat));
        gps.setText(TrackService.gpsLine);
        big.setText(TrackService.text);
        subT.setText(TrackService.sub);
        if ("out".equals(st)) { main.removeCallbacks(blink); main.post(blink); }
        else { main.removeCallbacks(blink); panel.setBackgroundColor("in".equals(st) ? GREEN : GREY); }
        ib.setText(TrackService.inBeat);
        sp.setText(TrackService.speed);
        ls.setText(TrackService.lastSig);
        map.invalidate();
    }

    // ------------------------------------------------------------------ small helpers
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(4), dp(4), dp(4), dp(4));
        return t;
    }

    private Button btn(String s, int bg, int fg) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextColor(fg);
        b.setAllCaps(false);
        b.setTextSize(16);
        GradientDrawable g = new GradientDrawable();
        g.setColor(bg);
        g.setCornerRadius(dp(14));
        b.setBackground(g);
        return b;
    }
}
