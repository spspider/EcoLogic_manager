package ro.ecologic.leaf;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

final class Client {
    private final Context context;
    private SSLSocketFactory legacyFactory;
    Client(Context context) { this.context = context.getApplicationContext(); }

    String get(String base, String path) throws IOException {
        return request(base, path, null, null, null, 8000, false);
    }

    String identity(String base, int timeout) throws IOException {
        return Protocol.deviceId(request(base, Protocol.function("{\"get_device_id\":1}"),
                null, null, null, timeout, false));
    }

    boolean wifiReady() {
        return Build.VERSION.SDK_INT < 21 || WifiHttp.current(context) != null;
    }

    void provisionWifi(String base, String expectedId, String form) throws IOException {
        if (!expectedId.equals(identity(base, 3000))) {
            throw new IOException("A different device answered. Wi-Fi settings were not sent.");
        }
        request(base, "/wifisave", form, null, null, 8000, false);
        try {
            request(base, Protocol.function("{\"reboot\":1}"), null, null, null, 5000, true);
        } catch (IOException e) {
            throw new IOException("Wi-Fi was saved, but the restart was not confirmed. Reconnect and try again.", e);
        }
    }

    String request(String base, String path, String form, String user, String password,
            int timeout, boolean reboot) throws IOException {
        URL url = new URL(base + path);
        HttpURLConnection connection = Build.VERSION.SDK_INT >= 21 && "http".equals(url.getProtocol())
                ? WifiHttp.open(context, url) : (HttpURLConnection) url.openConnection();
        try {
            connection.setConnectTimeout(timeout);
            connection.setReadTimeout(timeout);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Connection", "close");
            if (connection instanceof HttpsURLConnection && Build.VERSION.SDK_INT <= 25) {
                ((HttpsURLConnection) connection).setSSLSocketFactory(legacyFactory());
            }
            if (user != null && !user.isEmpty()) {
                if (!(connection instanceof HttpsURLConnection)) {
                    throw new IOException("Server login requires HTTPS.");
                }
                String auth = Base64.encodeToString((user + ":" + password).getBytes("UTF-8"), Base64.NO_WRAP);
                connection.setRequestProperty("Authorization", "Basic " + auth);
            }
            if (form != null) {
                byte[] bytes = form.getBytes("UTF-8");
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                connection.setFixedLengthStreamingMode(bytes.length);
                java.io.OutputStream out = connection.getOutputStream();
                try { out.write(bytes); } finally { out.close(); }
            }
            int code = connection.getResponseCode();
            if (reboot && code == 302) return "Reboot accepted";
            if (code == 401) throw new IOException("Server login required or incorrect. Enter your server username and password in Settings.");
            if (code == 403) throw new IOException("This server account does not have access to that device.");
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code + " from " + base + path.split("\\?")[0]);
            InputStream in = connection.getInputStream();
            try {
                ByteArrayOutputStream result = new ByteArrayOutputStream();
                byte[] buffer = new byte[2048];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (result.size() + count > 262144) throw new IOException("Device response exceeded 256 KB.");
                    result.write(buffer, 0, count);
                }
                return result.toString("UTF-8");
            } finally { in.close(); }
        } finally { connection.disconnect(); }
    }

    private synchronized SSLSocketFactory legacyFactory() throws IOException {
        if (legacyFactory != null) return legacyFactory;
        try {
            TrustManagerFactory platform = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            platform.init((KeyStore) null);
            KeyStore supplemental = KeyStore.getInstance(KeyStore.getDefaultType());
            supplemental.load(null, null);
            InputStream certificate = context.getResources().openRawResource(R.raw.isrg_root_x1);
            try {
                supplemental.setCertificateEntry("isrg-root-x1",
                        CertificateFactory.getInstance("X.509").generateCertificate(certificate));
            } finally { certificate.close(); }
            TrustManagerFactory additional = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            additional.init(supplemental);
            final X509TrustManager system = x509(platform);
            final X509TrustManager isrg = x509(additional);
            X509TrustManager combined = new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                    system.checkClientTrusted(chain, authType);
                }
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                    try { system.checkServerTrusted(chain, authType); }
                    catch (CertificateException missingPlatformAnchor) { isrg.checkServerTrusted(chain, authType); }
                }
                @Override public X509Certificate[] getAcceptedIssuers() {
                    X509Certificate[] first = system.getAcceptedIssuers();
                    X509Certificate[] second = isrg.getAcceptedIssuers();
                    X509Certificate[] both = new X509Certificate[first.length + second.length];
                    System.arraycopy(first, 0, both, 0, first.length);
                    System.arraycopy(second, 0, both, first.length, second.length);
                    return both;
                }
            };
            SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(null, new TrustManager[] {combined}, null);
            legacyFactory = Build.VERSION.SDK_INT <= 19 ? new Tls12(tls.getSocketFactory()) : tls.getSocketFactory();
            return legacyFactory;
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("Cannot initialize verified legacy HTTPS trust.", e);
        }
    }

    private static X509TrustManager x509(TrustManagerFactory factory) throws IOException {
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager) return (X509TrustManager) manager;
        }
        throw new IOException("No platform X.509 trust manager is available.");
    }

    private static final class WifiHttp {
        static Network current(Context context) {
            WifiManager wifi = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo wifiInfo = wifi == null ? null : wifi.getConnectionInfo();
            android.net.DhcpInfo lease = wifi == null ? null : wifi.getDhcpInfo();
            if (wifiInfo == null || wifiInfo.getIpAddress() == 0 || lease == null
                    || lease.ipAddress != wifiInfo.getIpAddress()
                    || wifiInfo.getSupplicantState() != android.net.wifi.SupplicantState.COMPLETED) return null;
            String ssid = wifiInfo.getSSID();
            int ip = Integer.reverseBytes(wifiInfo.getIpAddress());
            String expected = ((ip >>> 24) & 255) + "." + ((ip >>> 16) & 255) + "."
                    + ((ip >>> 8) & 255) + "." + (ip & 255);
            ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network network : manager.getAllNetworks()) {
                NetworkInfo info = manager.getNetworkInfo(network);
                android.net.LinkProperties links = manager.getLinkProperties(network);
                if (info == null || info.getType() != ConnectivityManager.TYPE_WIFI
                        || !info.isConnected() || links == null) continue;
                if (ssid != null && !"<unknown ssid>".equals(ssid)
                        && !ssid.replace("\"", "").equals(info.getExtraInfo() == null
                        ? "" : info.getExtraInfo().replace("\"", ""))) continue;
                for (android.net.LinkAddress address : links.getLinkAddresses()) {
                    if (expected.equals(address.getAddress().getHostAddress())) return network;
                }
            }
            return null;
        }

        static HttpURLConnection open(Context context, URL url) throws IOException {
            Network network = current(context);
            if (network == null) throw new IOException("Wi-Fi is still preparing its IP route. Wait a moment, then retry.");
            return (HttpURLConnection) network.openConnection(url);
        }
    }

    private static final class Tls12 extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        Tls12(SSLSocketFactory delegate) { this.delegate = delegate; }
        private Socket enable(Socket socket) {
            if (socket instanceof SSLSocket) ((SSLSocket) socket).setEnabledProtocols(new String[] {"TLSv1.2"});
            return socket;
        }
        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }
        @Override public Socket createSocket() throws IOException { return enable(delegate.createSocket()); }
        @Override public Socket createSocket(Socket s, String h, int p, boolean c) throws IOException { return enable(delegate.createSocket(s, h, p, c)); }
        @Override public Socket createSocket(String h, int p) throws IOException { return enable(delegate.createSocket(h, p)); }
        @Override public Socket createSocket(String h, int p, InetAddress l, int lp) throws IOException { return enable(delegate.createSocket(h, p, l, lp)); }
        @Override public Socket createSocket(InetAddress h, int p) throws IOException { return enable(delegate.createSocket(h, p)); }
        @Override public Socket createSocket(InetAddress h, int p, InetAddress l, int lp) throws IOException { return enable(delegate.createSocket(h, p, l, lp)); }
    }
}
