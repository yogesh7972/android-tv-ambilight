package io.github.cleanyourtv.ambilight;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AmbilightService extends Service {
    static final String ACTION_AMBIENCE = "com.gathin.tvhome.ACTION_AMBIENCE";
    static final String ACTION_SET_AMBILIGHT = "com.gathin.tvhome.ACTION_SET_AMBILIGHT";
    static final String ACTION_QUERY_AMBILIGHT = "com.gathin.tvhome.ACTION_QUERY_AMBILIGHT";
    static final String ACTION_AMBILIGHT_POPUP = "com.gathin.tvhome.ACTION_AMBILIGHT_POPUP";
    static final String LAUNCHER_PKG = "com.gathin.tvhome";
    static final String ACTION_RELOAD = "io.github.cleanyourtv.ambilight.RELOAD";
    static final String ACTION_TOGGLE = "io.github.cleanyourtv.ambilight.TOGGLE";
    static final String ACTION_DISABLE_WARM = "io.github.cleanyourtv.ambilight.DISABLE_WARM";

    interface LiveListener {
        void onColors(int primary, int secondary, int accent);
    }

    static volatile boolean running;
    static volatile int lastPrimary = 0xFFFF1A38;
    static volatile int lastSecondary = 0xFF00A8FF;
    static volatile int lastAccent = 0xFFFF7A00;
    static volatile int lastLeft = 0xFFFF1A38;
    static volatile int lastRight = 0xFF00A8FF;
    static volatile LiveListener liveListener;

    private static final String CHANNEL_ID = "ambilight_sync";
    private static final String DESCRIPTOR = "io.github.cleanyourtv.ambilight.IAmbience";
    private static final int TX_AMBIENCE = IBinder.FIRST_CALL_TRANSACTION;
    private static final int TX_TOGGLE = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final long MIN_INTERVAL_MS = 105L;
    private static final float SMOOTH = 0.88f;

    private final Object stateLock = new Object();
    private ExecutorService executor;
    private volatile AmbilightConfig cfg;
    private volatile int trustedLauncherUid = -2;
    private volatile int latestStartId;
    private long lastSentAt;
    private int smoothP, smoothS, smoothA, smoothL, smoothR;
    private boolean hasSmooth;

    private final Binder ambienceBinder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == TX_TOGGLE) {
                data.enforceInterface(DESCRIPTOR);
                if (!isTrustedCaller(Binder.getCallingUid())) return false;
                toggleFromShortcut(AmbilightService.this);
                return true;
            }
            if (code != TX_AMBIENCE) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(DESCRIPTOR);
            if (!isTrustedCaller(Binder.getCallingUid())) return false;
            int p = data.readInt();
            int s = data.readInt();
            int a = data.readInt();
            int l = data.readInt();
            int r = data.readInt();
            onNewAmbience(p, s, a, l, r);
            return true;
        }
    };

    private boolean isTrustedCaller(int uid) {
        if (uid == Process.myUid()) return true;
        int cached = trustedLauncherUid;
        if (cached == -2) {
            try {
                cached = getPackageManager().getPackageUid(LAUNCHER_PKG, 0);
            } catch (PackageManager.NameNotFoundException e) {
                cached = -1;
            }
            trustedLauncherUid = cached;
        }
        return cached > 0 && uid == cached;
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String act = intent.getAction();
            if (ACTION_QUERY_AMBILIGHT.equals(act)) {
                AmbilightConfig c = cfg;
                tellLauncher(c != null && c.syncApps);
                return;
            }
            if (!ACTION_AMBIENCE.equals(act)) return;
            int p = intent.getIntExtra("primary", lastPrimary);
            int s = intent.getIntExtra("secondary", lastSecondary);
            int a = intent.getIntExtra("accent", lastAccent);
            int l = intent.getIntExtra("left", p);
            int r = intent.getIntExtra("right", s);
            onNewAmbience(p, s, a, l, r);
        }
    };

    static void start(Context ctx) {
        Intent i = new Intent(ctx, AmbilightService.class).setAction(ACTION_RELOAD).putExtra("popup", true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    static void stopWarm(Context ctx) {
        if (!running) {
            AmbilightConfig c = AmbilightConfig.load(ctx);
            emitPopupStatic(ctx, false, 0xFFFFB454, "Ambilight Sync · OFF", warmSub(c));
            return;
        }
        ctx.startService(new Intent(ctx, AmbilightService.class).setAction(ACTION_DISABLE_WARM));
    }

    static void toggleFromShortcut(Context ctx) {
        Intent i = new Intent(ctx, AmbilightService.class).setAction(ACTION_TOGGLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    static void notifyReload(Context ctx) {
        notifyReload(ctx, false);
    }

    static void notifyReload(Context ctx, boolean showPopup) {
        if (!running) return;
        ctx.startService(new Intent(ctx, AmbilightService.class).setAction(ACTION_RELOAD).putExtra("popup", showPopup));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        executor = Executors.newSingleThreadExecutor();
        createChannel();
        Notification n = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Ambilight")
                .setContentText("Syncing room glow with TV")
                .setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setOngoing(true)
                .build();
        startForeground(101, n);
        IntentFilter f = new IntentFilter(ACTION_AMBIENCE);
        f.addAction(ACTION_QUERY_AMBILIGHT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(receiver, f);
        }
        reload(false);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        latestStartId = startId;
        String act = intent != null ? intent.getAction() : null;
        if (ACTION_TOGGLE.equals(act)) {
            AmbilightConfig current = AmbilightConfig.load(this);
            if (current.enabled) {
                disableWithWarmGlow(current, startId);
                return START_NOT_STICKY;
            }
            if (!current.isConfigured() || current.lightIds.isEmpty()) {
                emitPopupStatic(this, false, 0xFFFF6B4A, "Ambilight", "Select lights in Ambilight app");
                stopForeground(true);
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            running = true;
            current.enabled = true;
            current.save(this);
            reload(true);
            return START_STICKY;
        }
        if (ACTION_DISABLE_WARM.equals(act)) {
            disableWithWarmGlow(AmbilightConfig.load(this), startId);
            return START_NOT_STICKY;
        }
        if (ACTION_RELOAD.equals(act)) {
            reload(intent.getBooleanExtra("popup", false));
        }
        return START_STICKY;
    }

    private void reload(boolean showPopup) {
        AmbilightConfig c = AmbilightConfig.load(this);
        cfg = c;
        tellLauncher(c.syncApps);
        if (showPopup && c.enabled) {
            emitPopupStatic(this, true, lastLeft, "Ambilight Sync · ON",
                    c.lightIds.size() + " light(s) · " + c.maxBrightness + "%");
            pushLiveFrame(c);
        }
    }

    private void pushLiveFrame(AmbilightConfig c) {
        if (c == null || !c.isConfigured() || c.lightIds.isEmpty()) return;
        final int outL = lastLeft, outR = lastRight, outA = lastAccent;
        final List<String> targets = new java.util.ArrayList<>(c.lightIds);
        executor.execute(() -> {
            for (int i = 0; i < targets.size(); i++) {
                String id = targets.get(i);
                LightBackend.sendColor(c, id, colorForZone(c.zoneFor(id, i), outL, outR, outA), false);
            }
        });
    }

    private void disableWithWarmGlow(AmbilightConfig c, int stopId) {
        c.enabled = false;
        c.save(this);
        cfg = c;
        running = false;
        synchronized (stateLock) { hasSmooth = false; }
        tellLauncher(false);
        emitPopupStatic(this, false, 0xFFFFB454, "Ambilight Sync · OFF", warmSub(c));
        final List<String> targets = new java.util.ArrayList<>(c.lightIds);
        new Thread(() -> {
            for (String id : targets) {
                LightBackend.sendWarmGlow(c, id);
            }
            if (!running && latestStartId == stopId) {
                stopForeground(true);
                stopSelf(stopId);
            }
        }, "WarmGlowStop").start();
    }

    private static String warmSub(AmbilightConfig c) {
        return c.lightIds.isEmpty() ? "Lights stopped" : "Warm glow · " + c.lightIds.size() + " light(s)";
    }

    static void emitPopupStatic(Context ctx, boolean on, int dotColor, String title, String subtitle) {
        ctx.sendBroadcast(new Intent(ACTION_AMBILIGHT_POPUP)
                .setPackage(LAUNCHER_PKG)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("on", on)
                .putExtra("dotColor", dotColor)
                .putExtra("title", title)
                .putExtra("subtitle", subtitle));
    }

    private void tellLauncher(boolean sampleApps) {
        sendBroadcast(new Intent(ACTION_SET_AMBILIGHT)
                .setPackage(LAUNCHER_PKG)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("enabled", sampleApps)
                .putExtra("intervalMs", 336L));
    }

    private void onNewAmbience(int p, int s, int a, int left, int right) {
        int bp = punchBold(p), bs = punchBold(s), ba = punchBold(a), bl = punchBold(left), br = punchBold(right);
        final int outL, outR, outA;
        final AmbilightConfig c = cfg;
        synchronized (stateLock) {
            if (!hasSmooth) {
                smoothP = bp; smoothS = bs; smoothA = ba; smoothL = bl; smoothR = br;
                hasSmooth = true;
            } else {
                boolean jump = channelDelta(smoothL, bl) >= 65 || channelDelta(smoothR, br) >= 65;
                float t = jump ? 1.0f : SMOOTH;
                smoothP = punchBold(lerpColor(smoothP, bp, t));
                smoothS = punchBold(lerpColor(smoothS, bs, t));
                smoothA = punchBold(lerpColor(smoothA, ba, t));
                smoothL = punchBold(lerpColor(smoothL, bl, t));
                smoothR = punchBold(lerpColor(smoothR, br, t));
            }
            outL = smoothL;
            outR = smoothR;
            outA = smoothA;
            lastPrimary = smoothP;
            lastSecondary = smoothS;
            lastAccent = smoothA;
            lastLeft = smoothL;
            lastRight = smoothR;

            LiveListener l = liveListener;
            if (l != null) l.onColors(smoothL, smoothA, smoothR);

            if (c == null || !c.isConfigured() || c.lightIds.isEmpty()) return;
            long now = System.currentTimeMillis();
            if (now - lastSentAt < MIN_INTERVAL_MS) return;
            lastSentAt = now;
        }

        final List<String> targets = c.lightIds;
        executor.execute(() -> {
            for (int i = 0; i < targets.size(); i++) {
                String id = targets.get(i);
                int col = colorForZone(c.zoneFor(id, i), outL, outR, outA);
                LightBackend.sendColor(c, id, col, false);
            }
        });
    }

    private static int channelDelta(int a, int b) {
        int dr = Math.abs(Color.red(a) - Color.red(b));
        int dg = Math.abs(Color.green(a) - Color.green(b));
        int db = Math.abs(Color.blue(a) - Color.blue(b));
        return Math.max(dr, Math.max(dg, db));
    }

    static int colorForZone(String zone, int left, int right, int accent) {
        if (AmbilightConfig.ZONE_RIGHT.equals(zone)) return right;
        if (AmbilightConfig.ZONE_CENTER.equals(zone)) return accent;
        return left;
    }

    /** Keeps bulbs saturated and at full chromatic output instead of drifting through pastel greys during transitions. */
    static int punchBold(int rgb) {
        float[] hsv = new float[3];
        Color.colorToHSV(rgb, hsv);
        hsv[1] = Math.max(0.86f, Math.min(1.0f, 0.70f + 0.30f * hsv[1]));
        hsv[2] = 1.0f;
        return Color.HSVToColor(hsv);
    }

    private static int lerpColor(int from, int to, float t) {
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
        return Color.rgb(r, g, b);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Ambilight Sync", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
    }

    @Override
    public void onDestroy() {
        running = false;
        tellLauncher(false);
        try { unregisterReceiver(receiver); } catch (RuntimeException ignored) { }
        if (executor != null) executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return ambienceBinder;
    }
}
