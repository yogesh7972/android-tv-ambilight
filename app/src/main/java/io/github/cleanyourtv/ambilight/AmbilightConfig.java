package io.github.cleanyourtv.ambilight;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

final class AmbilightConfig {
    static final String MODE_WIZ = "wiz";
    static final String MODE_HUE = "hue";
    static final String MODE_HA = "ha";
    static final String ZONE_LEFT = "L";
    static final String ZONE_RIGHT = "R";
    static final String ZONE_CENTER = "C";
    static final String PUSHED_FILE = "config.json";

    private static final String PREFS = "ambilight_prefs";

    String mode = MODE_WIZ;
    String wizKey = "";
    String hueIp = "";
    String hueUser = "";
    String haUrl = "";
    String haToken = "";
    final List<String> lightIds = new ArrayList<>();
    final Map<String, String> lightZones = new HashMap<>();
    int maxBrightness = 100;
    boolean syncApps = true;
    boolean enabled = false;

    static AmbilightConfig load(Context ctx) {
        applyPushedFile(ctx);
        SharedPreferences p = prefs(ctx);
        AmbilightConfig cfg = new AmbilightConfig();
        String savedMode = p.getString("mode", MODE_WIZ);
        cfg.mode = (MODE_HUE.equals(savedMode) || MODE_HA.equals(savedMode)) ? savedMode : MODE_WIZ;
        cfg.wizKey = p.getString("wiz_key", "");
        cfg.hueIp = p.getString("hue_ip", "");
        cfg.hueUser = p.getString("hue_user", "");
        cfg.haUrl = p.getString("ha_url", "");
        cfg.haToken = p.getString("ha_token", "");
        cfg.maxBrightness = Math.max(20, Math.min(100, p.getInt("max_bri", 100)));
        cfg.syncApps = p.getBoolean("sync_apps", true);
        cfg.enabled = p.getBoolean("enabled", false);
        String rawIds = p.getString("light_ids", "");
        if (!rawIds.isEmpty()) {
            for (String s : rawIds.split(",")) {
                String id = s.trim();
                if (!id.isEmpty() && !cfg.lightIds.contains(id)) cfg.lightIds.add(id);
            }
        }
        String rawZones = p.getString("light_zones", "");
        if (!rawZones.isEmpty()) {
            for (String pair : rawZones.split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && eq + 1 < pair.length()) {
                    String id = pair.substring(0, eq).trim();
                    String z = normalizeZone(pair.substring(eq + 1).trim());
                    if (!id.isEmpty()) cfg.lightZones.put(id, z);
                }
            }
        }
        return cfg;
    }

    static String normalizeZone(String z) {
        if (ZONE_RIGHT.equalsIgnoreCase(z) || "right".equalsIgnoreCase(z)) return ZONE_RIGHT;
        if (ZONE_CENTER.equalsIgnoreCase(z) || "center".equalsIgnoreCase(z) || "accent".equalsIgnoreCase(z)) return ZONE_CENTER;
        return ZONE_LEFT;
    }

    String zoneFor(String id, int index) {
        String z = lightZones.get(id);
        if (z != null) return z;
        int slot = index % 3;
        return slot == 0 ? ZONE_LEFT : (slot == 1 ? ZONE_RIGHT : ZONE_CENTER);
    }

    void save(Context ctx) {
        StringBuilder zb = new StringBuilder();
        for (Map.Entry<String, String> entry : lightZones.entrySet()) {
            if (zb.length() > 0) zb.append(',');
            zb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        prefs(ctx).edit()
                .putString("mode", mode)
                .putString("wiz_key", wizKey)
                .putString("hue_ip", hueIp)
                .putString("hue_user", hueUser)
                .putString("ha_url", haUrl)
                .putString("ha_token", haToken)
                .putInt("max_bri", maxBrightness)
                .putBoolean("sync_apps", syncApps)
                .putBoolean("enabled", enabled)
                .putString("light_ids", String.join(",", lightIds))
                .putString("light_zones", zb.toString())
                .apply();
    }

    boolean isConfigured() {
        if (MODE_WIZ.equals(mode)) return true;
        if (MODE_HA.equals(mode)) return !haUrl.isEmpty() && !haToken.isEmpty();
        return !hueIp.isEmpty() && !hueUser.isEmpty();
    }

    private static void applyPushedFile(Context ctx) {
        File f = new File(ctx.getFilesDir(), PUSHED_FILE);
        if (!f.isFile()) return;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(65536, f.length())];
            int n = in.read(buf);
            if (n > 0) {
                JSONObject j = new JSONObject(new String(buf, 0, n, StandardCharsets.UTF_8));
                SharedPreferences.Editor e = prefs(ctx).edit();
                if (j.has("mode")) e.putString("mode", j.optString("mode", MODE_WIZ));
                if (j.has("wiz_key")) e.putString("wiz_key", j.optString("wiz_key", "").trim());
                if (j.has("hue_ip")) e.putString("hue_ip", j.optString("hue_ip", "").trim());
                if (j.has("hue_user")) e.putString("hue_user", j.optString("hue_user", "").trim());
                if (j.has("url")) e.putString("ha_url", normalizeUrl(j.optString("url", "")));
                if (j.has("token")) e.putString("ha_token", j.optString("token", "").trim());
                if (j.has("max_brightness")) e.putInt("max_bri", j.optInt("max_brightness", 100));
                if (j.has("enabled")) e.putBoolean("enabled", j.optBoolean("enabled", false));
                if (j.has("lights")) {
                    JSONArray arr = j.optJSONArray("lights");
                    if (arr != null) {
                        List<String> ids = new ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) {
                            String id = arr.optString(i, "").trim();
                            if (!id.isEmpty()) ids.add(id);
                        }
                        e.putString("light_ids", String.join(",", ids));
                    }
                }
                if (j.has("zones")) {
                    JSONObject zObj = j.optJSONObject("zones");
                    if (zObj != null) {
                        StringBuilder zb = new StringBuilder();
                        for (Iterator<String> it = zObj.keys(); it.hasNext(); ) {
                            String id = it.next().trim();
                            String z = normalizeZone(zObj.optString(id, ZONE_LEFT));
                            if (!id.isEmpty()) {
                                if (zb.length() > 0) zb.append(',');
                                zb.append(id).append('=').append(z);
                            }
                        }
                        e.putString("light_zones", zb.toString());
                    }
                }
                e.apply();
            }
        } catch (IOException | JSONException ignored) {
        } finally {
            f.delete();
        }
    }

    static String normalizeUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (!s.isEmpty() && !s.startsWith("http://") && !s.startsWith("https://")) {
            s = "http://" + s;
        }
        return s;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
