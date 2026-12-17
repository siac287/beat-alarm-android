package pk.beatalarm.driver;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Keeps running in the background (foreground service with a notification): reads the phone's GPS every second,
 * compares it with the driver's beat and rings an alarm while the driver is outside the beat.
 * Rules (same as the web app): alarm after 15 m outside for 4 s, stops when back inside; no alarm outside duty time
 * or while the rickshaw engine is off; without phone GPS the rickshaw tracker status is used.
 */
public class TrackService extends Service implements LocationListener {
    static final String CH_TRACK = "track", CH_ALERT = "alert", ACTION_TEST = "pk.beatalarm.driver.TEST";

    // ---- state shown by MainActivity (all touched on the main thread) ----
    static String status = "wait", text = "انتظار کریں…", sub = "", gpsLine = "📍 GPS شروع ہو رہا ہے…";
    static String name = "", beat = "", inBeat = "–", speed = "–", lastSig = "–";
    static boolean alarmOn = false, running = false, hasMe = false;
    static double meLat, meLng, trLat = Double.NaN, trLng = Double.NaN;
    static Geo geo;
    static Geo.Result where;
    static Runnable listener;

    private static final class Tr { String status = "nodata"; boolean duty = true; String time = ""; int speed = -1; int inBeat; }

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScheduledExecutorService ex;
    private LocationManager lm;
    private PowerManager.WakeLock wake;
    private MediaPlayer mp;
    private File siren;
    private Tr tr;
    private long trAt, fixAt, outSince;
    private volatile long geoAt;   // when the beat shape was last downloaded (0 = use cached copy until the first download)
    private double acc = 999;
    private boolean latched, started;
    private int outCount, id;
    private String server = "";

    static void start(Context c, int rickshawId, String serverUrl) {
        c.getSharedPreferences("beat", MODE_PRIVATE).edit().putInt("id", rickshawId).putString("server", serverUrl).putBoolean("running", true).apply();
        Intent i = new Intent(c, TrackService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    static void stop(Context c) {
        c.getSharedPreferences("beat", MODE_PRIVATE).edit().putBoolean("running", false).apply();
        c.stopService(new Intent(c, TrackService.class));
    }

    static void test(Context c) {
        Intent i = new Intent(c, TrackService.class);
        i.setAction(ACTION_TEST);
        c.startService(i);
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        SharedPreferences p = getSharedPreferences("beat", MODE_PRIVATE);
        createChannels();
        try {
            Notification n = notif("بیٹ الارم چل رہا ہے", "آپ کی لوکیشن چیک ہو رہی ہے", false);
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(1, n);
        } catch (Exception e) { stopSelf(); return START_NOT_STICKY; }
        if (!p.getBoolean("running", false) || p.getInt("id", 0) == 0) { stopForeground(true); stopSelf(); return START_NOT_STICKY; }
        id = p.getInt("id", 0);
        server = p.getString("server", "");
        running = true;
        if (i != null && ACTION_TEST.equals(i.getAction())) {
            alarmOnly(true);
            main.postDelayed(() -> { if (!latched) alarmOnly(false); }, 3000);
            return START_STICKY;
        }
        if (!started) { started = true; init(p); }
        return START_STICKY;
    }

    private void init(SharedPreferences p) {
        name = p.getString("name" + id, "");
        beat = p.getString("beatname" + id, "");
        status = "wait"; text = "انتظار کریں…"; sub = ""; gpsLine = "📍 GPS شروع ہو رہا ہے…";
        try { String g = p.getString("geo" + id, null); if (g != null) geo = Geo.parse(g); } catch (Exception ignored) { }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "beatalarm:track");
        wake.acquire();
        try {
            siren = new File(getCacheDir(), "siren.wav");
            try (FileOutputStream f = new FileOutputStream(siren)) { f.write(sirenWav()); }
        } catch (Exception ignored) { }
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        startGps();
        ex = Executors.newSingleThreadScheduledExecutor();
        ex.scheduleWithFixedDelay(this::poll, 0, 10, TimeUnit.SECONDS);
        main.postDelayed(tick, 2000);
        notifyChanged();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() { if (!running) return; decide(); main.postDelayed(this, 2000); }
    };

    private void startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            gpsLine = "📍 لوکیشن کی اجازت نہیں — موبائل سیٹنگ میں اس ایپ کو لوکیشن کی اجازت دیں";
            return;
        }
        try {
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) gpsLine = "📍 GPS بند ہے — موبائل کی لوکیشن آن کریں";
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, this, Looper.getMainLooper());
        } catch (SecurityException e) {
            gpsLine = "📍 لوکیشن کی اجازت نہیں";
        } catch (Exception e) {
            gpsLine = "📍 GPS شروع نہیں ہو سکا";
        }
    }

    // ---------- phone GPS ----------
    @Override
    public void onLocationChanged(Location l) {
        meLat = l.getLatitude(); meLng = l.getLongitude(); hasMe = true; acc = l.hasAccuracy() ? l.getAccuracy() : 50; fixAt = System.currentTimeMillis();
        gpsLine = "📍 GPS ٹھیک ہے (±" + Math.round(acc) + " میٹر)" + (acc > 100 ? " — کمزور، ٹریکر پر چل رہا ہے" : "");
        if (geo != null) where = geo.where(meLat, meLng);
        decide();
    }
    @Override public void onProviderEnabled(String p) { if (LocationManager.GPS_PROVIDER.equals(p)) gpsLine = "📍 GPS شروع ہو رہا ہے…"; }
    @Override public void onProviderDisabled(String p) { if (LocationManager.GPS_PROVIDER.equals(p)) { gpsLine = "📍 GPS بند ہے — موبائل کی لوکیشن آن کریں"; hasMe = false; decide(); } }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }

    // ---------- rickshaw tracker (server) ----------
    private void poll() {
        try {
            boolean wantGeo = geo == null || System.currentTimeMillis() - geoAt > 600000;
            String body = http(server + "/api/driver?id=" + id + (wantGeo ? "&geo" : ""));
            JSONObject d = new JSONObject(body);
            if (d.has("error")) throw new Exception(d.getString("error"));
            final Tr t = new Tr();
            t.status = d.optString("status", "nodata");
            t.duty = d.optBoolean("duty", true);
            t.time = d.optString("time", "");
            t.speed = d.isNull("speed") ? -1 : d.optInt("speed", -1);
            t.inBeat = d.optInt("inBeatSec", 0);
            final double la = d.isNull("lat") ? Double.NaN : d.optDouble("lat", Double.NaN), ln = d.isNull("lng") ? Double.NaN : d.optDouble("lng", Double.NaN);
            final String nm = d.optString("name", ""), bt = d.optString("beat", "");
            Geo g = null;
            if (d.has("geo") && !d.isNull("geo")) {
                String gs = d.getJSONObject("geo").toString();
                g = Geo.parse(gs);
                getSharedPreferences("beat", MODE_PRIVATE).edit().putString("geo" + id, gs).putString("name" + id, nm).putString("beatname" + id, bt).apply();
            }
            final Geo gg = g;
            main.post(() -> {
                tr = t; trAt = System.currentTimeMillis(); trLat = la; trLng = ln;
                if (!nm.isEmpty()) { name = nm; beat = bt; }
                if (gg != null) { geo = gg; geoAt = System.currentTimeMillis(); if (hasMe) where = geo.where(meLat, meLng); }
                inBeat = hm(t.inBeat); speed = t.speed >= 0 ? t.speed + " km/h" : "–"; lastSig = t12(t.time);
                decide();
            });
        } catch (Exception e) {
            main.post(this::decide);
        }
    }

    private static String http(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder(); String line;
            while ((line = r.readLine()) != null) sb.append(line);
            return sb.toString();
        } finally { c.disconnect(); }
    }

    // ---------- decision ----------
    private void decide() {
        long now = System.currentTimeMillis();
        boolean duty = tr == null || tr.duty, trFresh = tr != null && now - trAt < 60000;
        boolean gOK = where != null && geo != null && hasMe && now - fixAt < 25000 && acc <= 100;
        if (!duty) { set("off", "ڈیوٹی ٹائم نہیں", "الارم صرف ڈیوٹی ٹائم میں بجے گا"); alarm(false); latched = false; outSince = 0; return; }
        if (trFresh && "idle".equals(tr.status)) { set("idle", "انجن بند ہے", "رکشہ کھڑا ہے"); alarm(false); latched = false; outSince = 0; return; }
        if (gOK) {
            double o = where.out;
            if (latched ? o > 5 : o > 15) { if (outSince == 0) outSince = now; if (now - outSince >= 4000) latched = true; }
            else { outSince = 0; latched = false; }
            if (latched) { set("out", "آپ بیٹ سے باہر ہیں!", "بیٹ کا قریب ترین حصہ " + where.dir + " میں " + Math.round(where.out) + " میٹر دور ہے"); alarm(true); }
            else if (outSince != 0) { set("wait", "چیک ہو رہا ہے…", ""); alarm(false); }
            else { set("in", "آپ اپنی بیٹ میں ہیں", where.inside ? "کنارے سے " + Math.round(where.edge) + " میٹر اندر — کام جاری رکھیں" : "بیٹ کے بالکل کنارے پر"); alarm(false); }
            return;
        }
        if (tr == null) { set("wait", "انتظار کریں…", "سرور سے رابطہ ہو رہا ہے"); return; }
        String k = tr.status;                                    // no usable phone GPS: rickshaw tracker only
        outCount = k.equals("out") ? outCount + 1 : 0;
        if (k.equals("out") && outCount < 2) { set("wait", "چیک ہو رہا ہے…", ""); alarm(false); }
        else {
            if (k.equals("out")) set("out", "آپ بیٹ سے باہر ہیں!", "فوراً اپنی بیٹ میں واپس جائیں");
            else if (k.equals("in")) set("in", "آپ اپنی بیٹ میں ہیں", "کام جاری رکھیں");
            else if (k.equals("offline")) set("offline", "سگنل نہیں آ رہا", "رکشے کا ٹریکر سگنل نہیں دے رہا");
            else set("nodata", "ڈیٹا نہیں ملا", "تھوڑی دیر میں دوبارہ کوشش ہو گی");
            alarm(k.equals("out") && outCount >= 2);
        }
    }

    private void set(String st, String tx, String sb) {
        boolean changed = !st.equals(status) || !tx.equals(text);
        status = st; text = tx; sub = sb;
        if (changed) notifyChanged();
        if (listener != null) listener.run();
    }

    private void notifyChanged() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(1, notif("out".equals(status) ? "🚨 " + text : "بیٹ الارم: " + text, sub, false));
    }

    // ---------- alarm ----------
    private void alarm(boolean on) { if (on == alarmOn) return; alarmOnly(on); }

    private void alarmOnly(boolean on) {
        alarmOn = on;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (on) {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                if (am.getStreamVolume(AudioManager.STREAM_ALARM) < max * 8 / 10) am.setStreamVolume(AudioManager.STREAM_ALARM, max * 8 / 10, 0);
                stopSound();
                mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                mp.setDataSource(siren.getAbsolutePath());
                mp.setLooping(true);
                mp.prepare();
                mp.start();
            } catch (Exception ignored) { }
            long[] pat = {0, 900, 400, 900, 400};
            if (v != null) { if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pat, 0)); else v.vibrate(pat, 0); }
            nm.notify(2, notif("🚨 آپ بیٹ سے باہر ہیں!", "فوراً اپنی بیٹ میں واپس جائیں", true));
        } else {
            stopSound();
            if (v != null) v.cancel();
            nm.cancel(2);
        }
        if (listener != null) listener.run();
    }

    private void stopSound() {
        if (mp != null) { try { mp.stop(); } catch (Exception ignored) { } mp.release(); mp = null; }
    }

    private static byte[] sirenWav() {
        int r = 16000, n = (int) (r * 1.6);
        ByteBuffer b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + n * 2).put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1).putInt(r).putInt(r * 2)
                .putShort((short) 2).putShort((short) 16).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(n * 2);
        double ph = 0;
        for (int i = 0; i < n; i++) {
            double t = i / (double) r, f = t < 0.8 ? 700 + 875 * t : 1400 - 875 * (t - 0.8);
            ph += 2 * Math.PI * f / r;
            b.putShort((short) (Math.sin(ph) * 26000));
        }
        return b.array();
    }

    // ---------- notifications ----------
    private void createChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel a = new NotificationChannel(CH_TRACK, "Beat Alarm chal raha hai", NotificationManager.IMPORTANCE_LOW);
        NotificationChannel b = new NotificationChannel(CH_ALERT, "Beat se bahar", NotificationManager.IMPORTANCE_HIGH);
        b.setSound(null, null);
        b.enableVibration(false);
        nm.createNotificationChannel(a);
        nm.createNotificationChannel(b);
    }

    private Notification notif(String title, String body, boolean alert) {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, alert ? CH_ALERT : CH_TRACK) : new Notification.Builder(this);
        b.setSmallIcon(R.mipmap.ic_launcher).setContentTitle(title).setContentText(body).setContentIntent(pi).setOngoing(true).setOnlyAlertOnce(true);
        if (alert) { b.setCategory(Notification.CATEGORY_ALARM); if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH); }
        return b.build();
    }

    // ---------- helpers ----------
    static String hm(int s) { return (s / 3600) + "h " + String.format(java.util.Locale.US, "%02d", (s % 3600) / 60) + "m"; }

    static String t12(String iso) {
        try { int h = Integer.parseInt(iso.substring(11, 13)); return (h % 12 == 0 ? 12 : h % 12) + ":" + iso.substring(14, 16) + (h < 12 ? " AM" : " PM"); }
        catch (Exception e) { return "–"; }
    }

    @Override
    public void onDestroy() {
        running = false; started = false; hasMe = false; where = null; trLat = Double.NaN; trLng = Double.NaN;
        main.removeCallbacksAndMessages(null);
        if (lm != null) { try { lm.removeUpdates(this); } catch (Exception ignored) { } }
        if (ex != null) ex.shutdownNow();
        alarmOnly(false);
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }
}
