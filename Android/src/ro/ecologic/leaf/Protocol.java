package ro.ecologic.leaf;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.Locale;

public final class Protocol {
    private Protocol() {}

    public static String deviceId(String text) {
        String id = text.trim().toUpperCase(Locale.US);
        if (!id.matches("[0-9A-F]{12}")) {
            throw new IllegalArgumentException("The response is not a full EcoLogic MAC device ID.");
        }
        return id;
    }

    public static String localBase(String input) {
        String base = input.trim();
        if (!base.contains("://")) base = "http://" + base;
        URI uri = URI.create(base);
        String host = uri.getHost();
        if (!"http".equals(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))
                || uri.getPort() < -1 || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Enter a local HTTP device address, without a path or login.");
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("Use the device's private IPv4 address, for example 192.168.4.1.");
        }
        int[] ip = new int[4];
        for (int i = 0; i < 4; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) {
                throw new IllegalArgumentException("Invalid IPv4 address.");
            }
            ip[i] = Integer.parseInt(parts[i]);
            if (ip[i] > 255) throw new IllegalArgumentException("Invalid IPv4 address.");
        }
        if (!(ip[0] == 10 || (ip[0] == 172 && ip[1] >= 16 && ip[1] <= 31)
                || (ip[0] == 192 && ip[1] == 168))) {
            throw new IllegalArgumentException("Only private LAN addresses are allowed for unencrypted device HTTP.");
        }
        return "http://" + host + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    public static String serverBase(String input) {
        URI uri = URI.create(input.trim());
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || uri.getPort() == 0
                || uri.getPort() < -1 || uri.getPort() > 65535
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) {
            throw new IllegalArgumentException("Use an HTTPS server origin, for example https://ecologic.go.ro.");
        }
        String value = input.trim();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    public static boolean hotspot(String ssid) {
        return ssid != null && ssid.toLowerCase(Locale.US).matches("ecologic_.*[0-9a-f]{6}");
    }

    public static String encode(String text) {
        try {
            return URLEncoder.encode(text, "UTF-8");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public static String function(String json) {
        return "/function?data=" + encode(json);
    }

    public static int widgetType(String type) {
        if ("toggle".equals(type)) return 1;
        if ("simple-btn".equals(type)) return 2;
        if ("range".equals(type)) return 3;
        if ("progress-bar".equals(type)) return 4;
        if ("chart".equals(type)) return 5;
        if ("text".equals(type)) return 6;
        if ("graph".equals(type)) return 7;
        return type.matches("[1-7]") ? Integer.parseInt(type) : 0;
    }

    public static String ajax(int index, int value) {
        if (index < 0 || index > 127 || value < 0 || value > 1024) {
            throw new IllegalArgumentException("Invalid device command.");
        }
        return "?data=" + encode("{\"t\":" + index + ",\"v\":" + value + "}");
    }

    public static String wifiForm(String ssid, String password, boolean open) {
        int ssidBytes = ssid.getBytes(Charset.forName("UTF-8")).length;
        int passBytes = password.getBytes(Charset.forName("UTF-8")).length;
        if (ssidBytes == 0 || ssidBytes > 30) {
            throw new IllegalArgumentException("This firmware accepts a Wi-Fi name of 1-30 UTF-8 bytes.");
        }
        // handleWifiSave() uses a 32-byte buffer with toCharArray(..., sizeof(buffer) - 1).
        if (!open && (passBytes < 8 || passBytes > 30)) {
            throw new IllegalArgumentException("This firmware accepts a Wi-Fi password of 8-30 UTF-8 bytes.");
        }
        if (open) {
            throw new IllegalArgumentException("This firmware retains the previous password when an empty one is sent. "
                    + "Open-network provisioning cannot be confirmed safely; use a secured network.");
        }
        return "n=" + encode(ssid) + "&p=" + encode(password) + "&mode=3";
    }
}
