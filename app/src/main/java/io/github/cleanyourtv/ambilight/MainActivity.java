package io.github.cleanyourtv.ambilight;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements AmbilightService.LiveListener {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private AmbilightConfig cfg;
    private List<LightBackend.LightInfo> discoveredLights = new ArrayList<>();
    private float density;

    private View swatchP, swatchS, swatchA;
    private TextView statusText;
    private LinearLayout listBox;
    private boolean registeredHomePreview;

    private final BroadcastReceiver homePreview = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!AmbilightService.ACTION_AMBIENCE.equals(intent.getAction())) return;
            int p = intent.getIntExtra("primary", AmbilightService.lastPrimary);
            int s = intent.getIntExtra("secondary", AmbilightService.lastSecondary);
            int a = intent.getIntExtra("accent", AmbilightService.lastAccent);
            int l = intent.getIntExtra("left", p);
            int r = intent.getIntExtra("right", s);
            onColors(AmbilightService.punchBold(l), AmbilightService.punchBold(a), AmbilightService.punchBold(r));
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        cfg = AmbilightConfig.load(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF08090D);
        int padH = dp(48);
        int padV = dp(28);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padH, padV, padH, padV);
        scroll.addView(root);
        setContentView(scroll);

        // Header + live 3-color preview bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = makeText("Ambilight", 28f, 0xFFFFFFFF);
        statusText = makeText("", 13f, 0x99FFFFFF);
        titleCol.addView(title);
        titleCol.addView(statusText);
        header.addView(titleCol);

        LinearLayout swatches = new LinearLayout(this);
        swatches.setOrientation(LinearLayout.HORIZONTAL);
        swatches.setGravity(Gravity.CENTER_VERTICAL);
        swatchP = makeSwatch();
        swatchS = makeSwatch();
        swatchA = makeSwatch();
        swatches.addView(swatchP);
        swatches.addView(swatchS);
        swatches.addView(swatchA);
        header.addView(swatches);
        root.addView(header);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lbLp.topMargin = dp(18);
        root.addView(listBox, lbLp);

        if (cfg.enabled && !AmbilightService.running) {
            AmbilightService.start(this);
        }
        if (AmbilightConfig.MODE_WIZ.equals(cfg.mode) && !cfg.lightIds.isEmpty()) {
            discoveredLights = new ArrayList<>();
            for (String ip : cfg.lightIds) {
                discoveredLights.add(new LightBackend.LightInfo(ip, "WiZ Bulb · " + ip, ip + " · saved", false));
            }
            rebuildUi();
            refreshLights(false);
        } else {
            rebuildUi();
            refreshLights(AmbilightConfig.MODE_WIZ.equals(cfg.mode));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AmbilightService.liveListener = this;
        onColors(AmbilightService.lastLeft, AmbilightService.lastAccent, AmbilightService.lastRight);
        IntentFilter f = new IntentFilter(AmbilightService.ACTION_AMBIENCE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(homePreview, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(homePreview, f);
        }
        registeredHomePreview = true;
        updateStatusLine();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AmbilightService.liveListener = null;
        if (registeredHomePreview) {
            try { unregisterReceiver(homePreview); } catch (RuntimeException ignored) { }
            registeredHomePreview = false;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    @Override
    public void onColors(int primary, int secondary, int accent) {
        handler.post(() -> {
            tintSwatch(swatchP, primary);
            tintSwatch(swatchS, secondary);
            tintSwatch(swatchA, accent);
        });
    }

    private void rebuildUi() {
        listBox.removeAllViews();
        updateStatusLine();

        // 1. Master Toggle + Test
        addRow(cfg.enabled ? "Room Ambilight: ON" : "Room Ambilight: OFF",
                cfg.enabled ? "Streaming TV colours to selected lights" : "Tap to start syncing lights",
                v -> toggleSync());

        addRow("Sync Scope: " + (cfg.syncApps ? "Home + Apps" : "Home Cinema Stage only"),
                cfg.syncApps ? "Samples non-DRM app frames every 0.4s" : "Syncs when browsing Home",
                v -> {
                    cfg.syncApps = !cfg.syncApps;
                    cfg.save(this);
                    AmbilightService.notifyReload(this, true);
                    rebuildUi();
                });

        addRow("Max Brightness: " + cfg.maxBrightness + "%",
                "Tap to step brightness cap (20% - 100%)",
                v -> {
                    cfg.maxBrightness = cfg.maxBrightness >= 100 ? 20 : cfg.maxBrightness + 20;
                    cfg.save(this);
                    AmbilightService.notifyReload(this, true);
                    rebuildUi();
                });

        addRow("Test Light Pulse",
                "Flashes your selected lights with the current cinema palette",
                v -> testPulse());

        addSectionHeader("LIGHT SYSTEM");

        String backendLabel;
        if (AmbilightConfig.MODE_WIZ.equals(cfg.mode)) backendLabel = "Philips WiZ (Local UDP)";
        else if (AmbilightConfig.MODE_HA.equals(cfg.mode)) backendLabel = "Home Assistant";
        else backendLabel = "Philips Hue Bridge";

        addRow("Backend: " + backendLabel,
                "Tap to switch between Philips WiZ, Hue Bridge, and Home Assistant",
                v -> {
                    if (AmbilightConfig.MODE_WIZ.equals(cfg.mode)) cfg.mode = AmbilightConfig.MODE_HUE;
                    else if (AmbilightConfig.MODE_HUE.equals(cfg.mode)) cfg.mode = AmbilightConfig.MODE_HA;
                    else cfg.mode = AmbilightConfig.MODE_WIZ;
                    cfg.lightIds.clear();
                    discoveredLights.clear();
                    cfg.save(this);
                    AmbilightService.notifyReload(this);
                    rebuildUi();
                    if (cfg.isConfigured()) refreshLights(false);
                });

        if (AmbilightConfig.MODE_WIZ.equals(cfg.mode)) {
            addRow("Scan WiZ Bulbs on LAN",
                    discoveredLights.isEmpty()
                            ? "Discovers WiZ color bulbs over UDP port 38899 (no bridge needed)"
                            : discoveredLights.size() + " WiZ light(s) found — tap to re-scan",
                    v -> refreshLights(true));
            addRow("Add WiZ Bulb IP Manually",
                    "Enter a bulb IP (e.g. 192.168.1.4) directly",
                    v -> promptInput("WiZ Bulb IP Address", "", false, val -> {
                        String ip = val.trim();
                        if (!ip.isEmpty()) {
                            if (!cfg.lightIds.contains(ip)) cfg.lightIds.add(ip);
                            cfg.save(this);
                            AmbilightService.notifyReload(this);
                            refreshLights(true);
                        }
                    }));
            addRow("WiZ Signing Key: " + (cfg.wizKey.isEmpty() ? "Not set (optional)" : "Configured"),
                    "Only required if a bulb says 'Signed UDP (needs key)'",
                    v -> promptInput("WiZ 32-Hex UDP Signing Key", cfg.wizKey, true, val -> {
                        cfg.wizKey = val.trim();
                        cfg.save(this);
                        AmbilightService.notifyReload(this);
                        rebuildUi();
                    }));
        } else if (AmbilightConfig.MODE_HUE.equals(cfg.mode)) {
            addRow("Discover Hue Bridge on LAN",
                    cfg.hueIp.isEmpty() ? "Finds bridge via SSDP / Hue discovery" : "Bridge IP: " + cfg.hueIp,
                    v -> discoverHue());
            addRow("Hue Bridge IP: " + (cfg.hueIp.isEmpty() ? "Not set" : cfg.hueIp),
                    "Tap to enter or edit bridge IP",
                    v -> promptInput("Hue Bridge IP", cfg.hueIp, false, val -> {
                        cfg.hueIp = val.trim();
                        cfg.save(this);
                        rebuildUi();
                    }));
            addRow(cfg.hueUser.isEmpty() ? "Pair with Hue Bridge" : "Paired with Hue Bridge",
                    cfg.hueUser.isEmpty() ? "Press the Link button on your bridge, then tap here" : "Tap to re-pair or reload lights",
                    v -> pairHue());
        } else {
            addRow("Home Assistant URL: " + (cfg.haUrl.isEmpty() ? "Not set" : cfg.haUrl),
                    "Example: http://192.168.1.10:8123",
                    v -> promptInput("Home Assistant URL", cfg.haUrl, false, val -> {
                        cfg.haUrl = AmbilightConfig.normalizeUrl(val);
                        cfg.save(this);
                        rebuildUi();
                    }));
            addRow("Access Token: " + (cfg.haToken.isEmpty() ? "Not set" : "Configured"),
                    "Long-lived access token from Home Assistant Profile",
                    v -> promptInput("Long-Lived Access Token", cfg.haToken, true, val -> {
                        cfg.haToken = val.trim();
                        cfg.save(this);
                        rebuildUi();
                    }));
        }

        if (!AmbilightConfig.MODE_WIZ.equals(cfg.mode) && cfg.isConfigured()) {
            addRow("Refresh Available Lights",
                    discoveredLights.size() + " colour lights loaded",
                    v -> refreshLights(true));
        }

        if (!discoveredLights.isEmpty()) {
            addSectionHeader("SELECT ROOM LIGHTS (TAP TO CYCLE LEFT / RIGHT / OFF)");
            for (LightBackend.LightInfo light : discoveredLights) {
                int idx = cfg.lightIds.indexOf(light.id);
                boolean active = idx >= 0;
                String zoneCode = active ? cfg.zoneFor(light.id, idx) : "";
                String badge = "[  ] ";
                String zoneDesc = "Off · Tap to enable";
                if (active) {
                    if (AmbilightConfig.ZONE_RIGHT.equals(zoneCode)) {
                        badge = "[RIGHT] ";
                        zoneDesc = "Active · Right Side Zone · Tap to cycle";
                    } else if (AmbilightConfig.ZONE_CENTER.equals(zoneCode)) {
                        badge = "[CENTER] ";
                        zoneDesc = "Active · Center / Accent Zone · Tap to turn off";
                    } else {
                        badge = "[LEFT] ";
                        zoneDesc = "Active · Left Side Zone · Tap to cycle";
                    }
                }
                addRow(badge + light.name,
                        light.detail + " · " + zoneDesc,
                        v -> cycleLightZone(light.id));
            }
        }
    }

    private void cycleLightZone(String id) {
        int idx = cfg.lightIds.indexOf(id);
        if (idx < 0) {
            cfg.lightIds.add(id);
            boolean hasLeft = false, hasRight = false;
            for (int i = 0; i < cfg.lightIds.size() - 1; i++) {
                String z = cfg.zoneFor(cfg.lightIds.get(i), i);
                if (AmbilightConfig.ZONE_LEFT.equals(z)) hasLeft = true;
                if (AmbilightConfig.ZONE_RIGHT.equals(z)) hasRight = true;
            }
            cfg.lightZones.put(id, !hasLeft ? AmbilightConfig.ZONE_LEFT
                    : (!hasRight ? AmbilightConfig.ZONE_RIGHT : AmbilightConfig.ZONE_CENTER));
        } else {
            String cur = cfg.zoneFor(id, idx);
            if (AmbilightConfig.ZONE_LEFT.equals(cur)) {
                cfg.lightZones.put(id, AmbilightConfig.ZONE_RIGHT);
            } else if (AmbilightConfig.ZONE_RIGHT.equals(cur)) {
                cfg.lightZones.put(id, AmbilightConfig.ZONE_CENTER);
            } else {
                cfg.lightIds.remove(id);
                cfg.lightZones.remove(id);
            }
        }
        cfg.save(this);
        AmbilightService.notifyReload(this, true);
        rebuildUi();
    }

    private void updateStatusLine() {
        String target;
        if (AmbilightConfig.MODE_WIZ.equals(cfg.mode)) target = "Philips WiZ";
        else if (AmbilightConfig.MODE_HA.equals(cfg.mode)) target = "Home Assistant";
        else target = "Philips Hue";
        String state = cfg.enabled ? "Active" : "Standby";
        statusText.setText(state + " · " + target + " · " + cfg.lightIds.size() + " light(s)");
    }

    private void toggleSync() {
        if (!cfg.enabled && (!cfg.isConfigured() || cfg.lightIds.isEmpty())) {
            toast("Select at least one light first");
            return;
        }
        cfg.enabled = !cfg.enabled;
        cfg.save(this);
        if (cfg.enabled) AmbilightService.start(this);
        else AmbilightService.stopWarm(this);
        rebuildUi();
    }

    private void testPulse() {
        if (!cfg.isConfigured() || cfg.lightIds.isEmpty()) {
            toast("Select at least one light first");
            return;
        }
        toast("Sending vivid zone pulse...");
        final AmbilightConfig snap = AmbilightConfig.load(this);
        final int lCol = AmbilightService.punchBold(AmbilightService.lastLeft);
        final int rCol = AmbilightService.punchBold(AmbilightService.lastRight);
        final int aCol = AmbilightService.punchBold(AmbilightService.lastAccent);
        io.execute(() -> {
            String firstErr = null;
            int ok = 0;
            for (int i = 0; i < snap.lightIds.size(); i++) {
                String id = snap.lightIds.get(i);
                int col = AmbilightService.colorForZone(snap.zoneFor(id, i), lCol, rCol, aCol);
                String err = LightBackend.sendColor(snap, id, col, true);
                if (err == null) ok++;
                else if (firstErr == null) firstErr = err;
            }
            final int okCount = ok;
            final String errMsg = firstErr;
            handler.post(() -> {
                if (errMsg == null) toast("Pulsed " + okCount + " light(s)!");
                else if (okCount > 0) toast("Pulsed " + okCount + "; failed: " + errMsg);
                else toast(errMsg);
            });
        });
    }

    private void discoverHue() {
        toast("Searching network for Hue Bridge...");
        io.execute(() -> {
            LightBackend.Result<String> res = LightBackend.discoverHueBridge();
            handler.post(() -> {
                if (res.ok) {
                    cfg.hueIp = res.data;
                    cfg.save(this);
                    toast("Found Hue Bridge at " + res.data);
                    rebuildUi();
                } else {
                    toast(res.error);
                }
            });
        });
    }

    private void pairHue() {
        if (cfg.hueIp.isEmpty()) {
            toast("Set or discover Hue Bridge IP first");
            return;
        }
        toast("Pairing with Hue Bridge...");
        io.execute(() -> {
            LightBackend.Result<String> res = LightBackend.pairHueBridge(cfg.hueIp);
            handler.post(() -> {
                if (res.ok) {
                    cfg.hueUser = res.data;
                    cfg.save(this);
                    toast("Hue Bridge paired!");
                    rebuildUi();
                    refreshLights(true);
                } else {
                    toast(res.error);
                }
            });
        });
    }

    private void refreshLights(boolean fullScan) {
        if (!cfg.isConfigured()) return;
        final String mode = cfg.mode;
        if (AmbilightConfig.MODE_WIZ.equals(mode) && fullScan) {
            toast("Scanning LAN for Philips WiZ bulbs...");
        }
        io.execute(() -> {
            LightBackend.Result<List<LightBackend.LightInfo>> res;
            if (AmbilightConfig.MODE_WIZ.equals(mode)) {
                if (!fullScan && !cfg.lightIds.isEmpty()) {
                    res = LightBackend.Result.ok(LightBackend.probeWizKnown(cfg.lightIds));
                } else {
                    res = LightBackend.discoverWizLights();
                }
            } else if (AmbilightConfig.MODE_HA.equals(mode)) {
                res = LightBackend.listHaLights(cfg.haUrl, cfg.haToken);
            } else {
                res = LightBackend.listHueLights(cfg.hueIp, cfg.hueUser);
            }
            handler.post(() -> {
                if (!mode.equals(cfg.mode)) return;
                if (res.ok) {
                    discoveredLights = res.data;
                    // Preserve any manually added WiZ IPs that are temporarily offline
                    if (AmbilightConfig.MODE_WIZ.equals(mode)) {
                        for (String savedIp : cfg.lightIds) {
                            boolean seen = false;
                            for (LightBackend.LightInfo li : discoveredLights) {
                                if (li.id.equals(savedIp)) { seen = true; break; }
                            }
                            if (!seen) {
                                discoveredLights.add(new LightBackend.LightInfo(
                                        savedIp, "WiZ Bulb · " + savedIp, savedIp + " · saved (offline)", false));
                            }
                        }
                        if (cfg.lightIds.isEmpty()) {
                            for (LightBackend.LightInfo li : discoveredLights) {
                                if (!li.requiresSigning || !cfg.wizKey.isEmpty()) cfg.lightIds.add(li.id);
                            }
                            if (!cfg.lightIds.isEmpty()) {
                                cfg.save(this);
                                AmbilightService.notifyReload(this);
                            }
                        }
                    }
                    if (fullScan) toast("Loaded " + discoveredLights.size() + " colour light(s)");
                    rebuildUi();
                } else if (fullScan) {
                    toast(res.error);
                }
            });
        });
    }

    private void promptInput(String title, String initial, boolean secret, ValueCallback cb) {
        EditText edit = new EditText(this);
        edit.setText(initial);
        edit.setSingleLine(true);
        if (secret) edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(edit)
                .setPositiveButton("Save", (d, w) -> cb.onValue(edit.getText().toString()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    interface ValueCallback { void onValue(String v); }

    private void addSectionHeader(String text) {
        TextView tv = makeText(text, 12f, 0x80FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(18);
        lp.bottomMargin = dp(6);
        listBox.addView(tv, lp);
    }

    private void addRow(String title, String sub, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackgroundResource(R.drawable.row_background);
        row.setPadding(dp(18), dp(12), dp(18), dp(12));
        row.setOnClickListener(onClick);

        TextView t = makeText(title, 16f, 0xFFFFFFFF);
        TextView s = makeText(sub, 12.5f, 0x99FFFFFF);
        row.addView(t);
        row.addView(s);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        listBox.addView(row, lp);
    }

    private View makeSwatch() {
        View v = new View(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(34), dp(22));
        lp.setMarginStart(dp(8));
        v.setLayoutParams(lp);
        tintSwatch(v, Color.DKGRAY);
        return v;
    }

    private void tintSwatch(View v, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(8));
        d.setColor(0xFF000000 | color);
        d.setStroke(dp(1), 0x44FFFFFF);
        v.setBackground(d);
    }

    private TextView makeText(String s, float sp, int color) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        return tv;
    }

    private int dp(int v) { return Math.round(v * density); }
    private void toast(String msg) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }
}
