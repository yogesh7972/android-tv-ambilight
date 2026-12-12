package io.github.cleanyourtv.ambilight;

import android.graphics.Color;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Blocking LAN client for Philips WiZ (local UDP 38899), Philips Hue Bridge (REST v1), and Home Assistant.
 * Call all methods off the main thread.
 */
final class LightBackend {

    static final class LightInfo {
        final String id;
        final String name;
        final String detail;
        final boolean requiresSigning;

        LightInfo(String id, String name) {
            this(id, name, id, false);
        }

        LightInfo(String id, String name, String detail, boolean requiresSigning) {
            this.id = id;
            this.name = name;
            this.detail = detail;
            this.requiresSigning = requiresSigning;
        }
    }

    static final class Result<T> {
        final boolean ok;
        final T data;
        final String error;

        private Result(boolean ok, T data, String error) {
            this.ok = ok;
            this.data = data;
            this.error = error;
        }

        static <T> Result<T> ok(T data) { return new Result<>(true, data, null); }
        static <T> Result<T> err(String msg) { return new Result<>(false, null, msg); }
    }

    private static final int TIMEOUT_MS = 3500;
    private static final int WIZ_PORT = 38899;
    private static final Object WIZ_LOCK = new Object();
    private static final ConcurrentHashMap<String, InetAddress> WIZ_ADDR_CACHE = new ConcurrentHashMap<>();
    private static DatagramSocket wizStreamSocket;

    private LightBackend() {
    }

    /** Sends a cozy warm white glow (2700K) to a bulb when Ambilight sync is turned off. */
    static void sendWarmGlow(AmbilightConfig cfg, String lightId) {
        if (AmbilightConfig.MODE_WIZ.equals(cfg.mode)) {
            setWizWarm(lightId, cfg.wizKey);
        } else if (AmbilightConfig.MODE_HA.equals(cfg.mode)) {
            try {
                JSONObject payload = new JSONObject();
                payload.put("entity_id", lightId);
                payload.put("color_temp_kelvin", 2700);
                payload.put("brightness_pct", 65);
                payload.put("transition", 0.5);
                http("POST", cfg.haUrl + "/api/services/light/turn_on", cfg.haToken, payload.toString());
            } catch (Exception ignored) {
            }
        } else {
            try {
                http("PUT", "http://" + cfg.hueIp + "/api/" + cfg.hueUser + "/lights/" + lightId + "/state",
                        null, "{\"on\":true,\"ct\":370,\"bri\":165,\"transitiontime\":5}");
            } catch (Exception ignored) {
            }
        }
    }

    private static void setWizWarm(String ip, String hexSigningKey) {
        try {
            JSONObject params = new JSONObject();
            params.put("state", true);
            params.put("temp", 2700);
            params.put("dimming", 65);
            sendWizPayload(ip, hexSigningKey, "setPilot", params, false);
        } catch (Exception ignored) {
        }
    }

    /** Sends an ambient color to a single target light using the configured backend. Returns null on success. */
    static String sendColor(AmbilightConfig cfg, String lightId, int rgb, boolean checkReply) {
        if (AmbilightConfig.MODE_WIZ.equals(cfg.mode)) {
            return setWizColor(lightId, cfg.wizKey, rgb, cfg.maxBrightness, checkReply);
        }
        if (AmbilightConfig.MODE_HA.equals(cfg.mode)) {
            return setHaColor(cfg.haUrl, cfg.haToken, lightId, rgb, cfg.maxBrightness);
        }
        return setHueColor(cfg.hueIp, cfg.hueUser, lightId, rgb, cfg.maxBrightness);
    }

    // ---- Philips WiZ (UDP port 38899) -------------------------------------------------------------

    static Result<List<LightInfo>> discoverWizLights() {
        Map<String, LightInfo> found = new LinkedHashMap<>();
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setBroadcast(true);
            sock.setSoTimeout(300);
            byte[] req = "{\"method\":\"getSystemConfig\",\"params\":{}}".getBytes(StandardCharsets.UTF_8);

            Set<String> prefixes = new LinkedHashSet<>();
            Set<InetAddress> broadcasts = new LinkedHashSet<>();
            try {
                broadcasts.add(InetAddress.getByName("255.255.255.255"));
            } catch (Exception ignored) {
            }
            collectLocalSubnets(prefixes, broadcasts);

            for (int pass = 0; pass < 2; pass++) {
                for (InetAddress bcast : broadcasts) {
                    try {
                        sock.send(new DatagramPacket(req, req.length, bcast, WIZ_PORT));
                    } catch (Exception ignored) {
                    }
                }
                int sent = 0;
                for (String prefix : prefixes) {
                    for (int host = 1; host <= 254; host++) {
                        try {
                            sock.send(new DatagramPacket(req, req.length, InetAddress.getByName(prefix + host), WIZ_PORT));
                        } catch (Exception ignored) {
                        }
                        if ((++sent & 31) == 0) {
                            drainWizReplies(sock, found, 5);
                        }
                    }
                }
                drainWizReplies(sock, found, pass == 0 ? 180 : 1200);
            }
        } catch (Exception e) {
            return Result.err("WiZ LAN scan failed: " + e.getMessage());
        }

        if (found.isEmpty()) {
            return Result.err("No WiZ color bulbs answered on UDP 38899");
        }
        List<LightInfo> out = new ArrayList<>(found.values());
        Collections.sort(out, (a, b) -> Boolean.compare(a.requiresSigning, b.requiresSigning));
        return Result.ok(out);
    }

    static List<LightInfo> probeWizKnown(List<String> ips) {
        Map<String, LightInfo> found = new LinkedHashMap<>();
        if (ips == null || ips.isEmpty()) return new ArrayList<>();
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setSoTimeout(250);
            byte[] req = "{\"method\":\"getSystemConfig\",\"params\":{}}".getBytes(StandardCharsets.UTF_8);
            for (String ip : ips) {
                try {
                    sock.send(new DatagramPacket(req, req.length, InetAddress.getByName(ip), WIZ_PORT));
                } catch (Exception ignored) {
                }
            }
            drainWizReplies(sock, found, 600);
        } catch (Exception ignored) {
        }
        List<LightInfo> out = new ArrayList<>();
        for (String ip : ips) {
            LightInfo info = found.get(ip);
            out.add(info != null ? info : new LightInfo(ip, "WiZ Bulb · " + ip, ip + " · saved (offline/unreachable now)", false));
        }
        return out;
    }

    private static void collectLocalSubnets(Set<String> prefixes, Set<InetAddress> broadcasts) {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress addr = ia.getAddress();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    byte[] raw = addr.getAddress();
                    prefixes.add((raw[0] & 0xFF) + "." + (raw[1] & 0xFF) + "." + (raw[2] & 0xFF) + ".");
                    if (ia.getBroadcast() != null) broadcasts.add(ia.getBroadcast());
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void drainWizReplies(DatagramSocket sock, Map<String, LightInfo> out, long windowMs) {
        byte[] buf = new byte[2048];
        long until = System.currentTimeMillis() + windowMs;
        while (true) {
            long left = until - System.currentTimeMillis();
            if (left <= 0) break;
            try {
                sock.setSoTimeout((int) Math.max(10L, Math.min(250L, left)));
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                sock.receive(pkt);
                String ip = pkt.getAddress().getHostAddress();
                String body = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                JSONObject root = new JSONObject(body);
                JSONObject res = root.optJSONObject("result");
                if (res == null) continue;
                String module = res.optString("moduleName", "");
                String upper = module.toUpperCase(Locale.US);
                if (upper.contains("SOCKET") || upper.contains("PLUG")) continue;
                String mac = res.optString("mac", "");
                String shortMac = mac.length() >= 4 ? mac.substring(mac.length() - 4).toUpperCase(Locale.US) : ip;
                boolean signed = root.has("hmac") || res.has("sigTs");
                String kind = upper.contains("RGB") ? "WiZ RGB Bulb" : (upper.contains("TW") ? "WiZ White Bulb" : "WiZ Light");
                String name = kind + " · " + shortMac;
                String detail = ip + " · " + (module.isEmpty() ? "WiZ" : module)
                        + (signed ? " · Signed UDP (needs key)" : " · Open Local UDP");
                out.put(ip, new LightInfo(ip, name, detail, signed));
            } catch (java.net.SocketTimeoutException ignored) {
                // Keep waiting until the overall discovery window expires
            } catch (Exception ignored) {
                break;
            }
        }
    }

    static String setWizColor(String ip, String hexSigningKey, int rgb, int maxBriPct, boolean checkReply) {
        try {
            int r = Color.red(rgb), g = Color.green(rgb), b = Color.blue(rgb);
            int rawMax = Math.max(r, Math.max(g, b));
            if (rawMax == 0) {
                r = 255; g = 40; b = 60;
                rawMax = 255;
            }
            // Scale RGB proportionally so max channel hits 255 for punchy chromatic output; control brightness cleanly via WiZ dimming.
            float norm = 255f / rawMax;
            r = Math.min(255, Math.round(r * norm));
            g = Math.min(255, Math.round(g * norm));
            b = Math.min(255, Math.round(b * norm));
            int dimming = Math.max(20, Math.min(100, Math.round(maxBriPct * (0.85f + 0.15f * (rawMax / 255f)))));

            JSONObject params = new JSONObject();
            params.put("r", r);
            params.put("g", g);
            params.put("b", b);
            params.put("dimming", dimming);
            return sendWizPayload(ip, hexSigningKey, "setPilot", params, checkReply);
        } catch (Exception e) {
            return ip + ": " + e.getMessage();
        }
    }

    private static String sendWizPayload(String ip, String hexSigningKey, String method, JSONObject params,
                                         boolean checkReply) {
        try {
            JSONObject req = new JSONObject();
            req.put("method", method);
            String key = hexSigningKey == null ? "" : hexSigningKey.trim();
            if (!key.isEmpty()) {
                params.put("sigTs", System.currentTimeMillis() / 1000L);
                String hmac = signWizParams(params.toString(), key);
                req.put("env", "pro");
                req.put("params", params);
                req.put("hmac", hmac);
            } else {
                req.put("params", params);
            }

            byte[] payload = req.toString().getBytes(StandardCharsets.UTF_8);
            InetAddress addr = WIZ_ADDR_CACHE.get(ip);
            if (addr == null) {
                addr = InetAddress.getByName(ip);
                WIZ_ADDR_CACHE.put(ip, addr);
            }
            if (!checkReply) {
                synchronized (WIZ_LOCK) {
                    if (wizStreamSocket == null || wizStreamSocket.isClosed()) {
                        wizStreamSocket = new DatagramSocket();
                        try {
                            wizStreamSocket.setTrafficClass(0x10); // IPTOS_LOWDELAY
                        } catch (Exception ignored) {
                        }
                    }
                    wizStreamSocket.send(new DatagramPacket(payload, payload.length, addr, WIZ_PORT));
                }
                return null;
            }

            try (DatagramSocket sock = new DatagramSocket()) {
                sock.setSoTimeout(1200);
                sock.send(new DatagramPacket(payload, payload.length, addr, WIZ_PORT));
                byte[] buf = new byte[1024];
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                sock.receive(pkt);
                String reply = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                JSONObject obj = new JSONObject(reply);
                if (obj.has("error")) {
                    JSONObject err = obj.getJSONObject("error");
                    int code = err.optInt("code", 0);
                    String msg = err.optString("message", "WiZ error");
                    if (code == -32605 || code == -32602) {
                        return ip + ": bulb rejected unsigned command (" + msg + ") — add WiZ Signing Key";
                    }
                    return ip + ": " + msg;
                }
                return null;
            }
        } catch (Exception e) {
            return ip + ": " + e.getMessage();
        }
    }

    private static String signWizParams(String compactParamsJson, String hexKey) throws Exception {
        if (hexKey.length() % 2 != 0) throw new IllegalArgumentException("Signing key must be 32 hex chars");
        byte[] keyBytes = new byte[hexKey.length() / 2];
        for (int i = 0; i < keyBytes.length; i++) {
            int hi = Character.digit(hexKey.charAt(i * 2), 16);
            int lo = Character.digit(hexKey.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("Invalid hex in WiZ signing key");
            keyBytes[i] = (byte) ((hi << 4) + lo);
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(keyBytes, "HmacSHA256"));
        byte[] digest = mac.doFinal(compactParamsJson.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(digest, Base64.NO_WRAP);
    }

    // ---- Philips Hue Bridge -----------------------------------------------------------------------

    static Result<String> discoverHueBridge() {
        // 1. Try Hue cloud discovery first
        try {
            String body = http("GET", "https://discovery.meethue.com", null, null);
            JSONArray arr = new JSONArray(body);
            if (arr.length() > 0) {
                String ip = arr.getJSONObject(0).optString("internalipaddress", "").trim();
                if (!ip.isEmpty()) return Result.ok(ip);
            }
        } catch (Exception ignored) {
        }
        // 2. Fallback: local SSDP M-SEARCH for IpBridge
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setSoTimeout(2200);
            byte[] req = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
                    + "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:schemas-upnp-org:device:basic:1\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8);
            sock.send(new DatagramPacket(req, req.length, InetAddress.getByName("239.255.255.250"), 1900));
            byte[] buf = new byte[2048];
            long until = System.currentTimeMillis() + 2400;
            while (System.currentTimeMillis() < until) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                sock.receive(pkt);
                String reply = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                if (reply.contains("IpBridge") || reply.contains("hue-bridgeid")) {
                    return Result.ok(pkt.getAddress().getHostAddress());
                }
            }
        } catch (Exception ignored) {
        }
        return Result.err("No Hue Bridge found on LAN — enter IP manually");
    }

    static Result<String> pairHueBridge(String ip) {
        try {
            String body = http("POST", "http://" + ip + "/api", null, "{\"devicetype\":\"cleanyourtv#ambilight\"}");
            JSONArray arr = new JSONArray(body);
            JSONObject obj = arr.getJSONObject(0);
            if (obj.has("success")) {
                String user = obj.getJSONObject("success").getString("username");
                return Result.ok(user);
            }
            if (obj.has("error")) {
                int type = obj.getJSONObject("error").optInt("type", 0);
                if (type == 101) return Result.err("Press the Link button on your Hue Bridge, then tap Pair again");
                return Result.err(obj.getJSONObject("error").optString("description", "Hue pairing failed"));
            }
            return Result.err("Unexpected response from Hue Bridge");
        } catch (Exception e) {
            return Result.err("Bridge unreachable: " + e.getMessage());
        }
    }

    static Result<List<LightInfo>> listHueLights(String ip, String user) {
        try {
            String body = http("GET", "http://" + ip + "/api/" + user + "/lights", null, null);
            JSONObject root = new JSONObject(body);
            List<LightInfo> out = new ArrayList<>();
            for (Iterator<String> it = root.keys(); it.hasNext(); ) {
                String id = it.next();
                JSONObject item = root.optJSONObject(id);
                if (item == null) continue;
                JSONObject state = item.optJSONObject("state");
                if (state != null && (state.has("xy") || state.has("hue"))) {
                    out.add(new LightInfo(id, item.optString("name", "Light " + id)));
                }
            }
            return Result.ok(out);
        } catch (Exception e) {
            return Result.err("Failed to list Hue lights: " + e.getMessage());
        }
    }

    static String setHueColor(String ip, String user, String lightId, int rgb, int maxBriPct) {
        try {
            float[] xy = rgbToXy(rgb);
            int bri = rgbToBri(rgb, maxBriPct);
            String payload = "{\"on\":true,\"bri\":" + bri + ",\"xy\":[" + xy[0] + "," + xy[1] + "],\"transitiontime\":4}";
            http("PUT", "http://" + ip + "/api/" + user + "/lights/" + lightId + "/state", null, payload);
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    // ---- Home Assistant ---------------------------------------------------------------------------

    static Result<List<LightInfo>> listHaLights(String baseUrl, String token) {
        try {
            String body = http("GET", baseUrl + "/api/states", token, null);
            JSONArray arr = new JSONArray(body);
            List<LightInfo> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject st = arr.optJSONObject(i);
                if (st == null) continue;
                String id = st.optString("entity_id", "");
                if (!id.startsWith("light.")) continue;
                JSONObject attrs = st.optJSONObject("attributes");
                String name = attrs != null ? attrs.optString("friendly_name", id) : id;
                if (supportsColor(attrs)) out.add(new LightInfo(id, name));
            }
            return Result.ok(out);
        } catch (Exception e) {
            return Result.err("Home Assistant unreachable: " + e.getMessage());
        }
    }

    private static boolean supportsColor(JSONObject attrs) {
        if (attrs == null) return false;
        JSONArray modes = attrs.optJSONArray("supported_color_modes");
        if (modes == null) return true;
        for (int i = 0; i < modes.length(); i++) {
            String m = modes.optString(i, "");
            if ("hs".equals(m) || "rgb".equals(m) || "rgbw".equals(m) || "rgbww".equals(m) || "xy".equals(m)) {
                return true;
            }
        }
        return false;
    }

    static String setHaColor(String baseUrl, String token, String entityId, int rgb, int maxBriPct) {
        try {
            int r = Color.red(rgb), g = Color.green(rgb), b = Color.blue(rgb);
            int briPct = Math.max(8, Math.round(maxBriPct * (0.45f + 0.55f * (Math.max(r, Math.max(g, b)) / 255f))));
            JSONObject payload = new JSONObject();
            payload.put("entity_id", entityId);
            payload.put("rgb_color", new JSONArray().put(r).put(g).put(b));
            payload.put("brightness_pct", Math.min(100, briPct));
            payload.put("transition", 0.4);
            http("POST", baseUrl + "/api/services/light/turn_on", token, payload.toString());
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    // ---- Color Math & HTTP ------------------------------------------------------------------------

    private static int rgbToBri(int rgb, int maxBriPct) {
        int maxChannel = Math.max(Color.red(rgb), Math.max(Color.green(rgb), Color.blue(rgb)));
        float scaled = (maxBriPct / 100f) * (0.45f + 0.55f * (maxChannel / 255f));
        return Math.max(12, Math.min(254, Math.round(scaled * 254f)));
    }

    private static float[] rgbToXy(int rgb) {
        double r = gamma(Color.red(rgb) / 255.0);
        double g = gamma(Color.green(rgb) / 255.0);
        double b = gamma(Color.blue(rgb) / 255.0);
        double x = r * 0.664511 + g * 0.154324 + b * 0.162028;
        double y = r * 0.283881 + g * 0.668433 + b * 0.047685;
        double z = r * 0.000088 + g * 0.072310 + b * 0.986039;
        double sum = x + y + z;
        if (sum <= 0.0) return new float[]{0.3127f, 0.3290f};
        return new float[]{
                Math.round((x / sum) * 10000.0) / 10000f,
                Math.round((y / sum) * 10000.0) / 10000f
        };
    }

    private static double gamma(double v) {
        return v > 0.04045 ? Math.pow((v + 0.055) / 1.055, 2.4) : v / 12.92;
    }

    private static String http(String method, String url, String bearer, String body) throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestProperty("Accept", "application/json");
            if (bearer != null && !bearer.isEmpty()) {
                c.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String reply = "";
            if (in != null) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] tmp = new byte[4096];
                for (int n; (n = in.read(tmp)) > 0; ) buf.write(tmp, 0, n);
                reply = buf.toString(StandardCharsets.UTF_8.name());
            }
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code + ": " + reply);
            return reply;
        } finally {
            c.disconnect();
        }
    }
}
