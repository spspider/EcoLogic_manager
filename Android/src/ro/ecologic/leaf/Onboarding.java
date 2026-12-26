package ro.ecologic.leaf;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class Onboarding {
    static final String AP = "http://192.168.4.1";
    interface Listener {
        void progress(String message);
        void credentials(Devices.Device device, JSONObject networks, String home);
        void finished(Devices.Device device, String error);
        void systemWifi(String network);
    }
    private interface Step { void run() throws IOException, JSONException; }
    private final Devices store;
    private final WifiManager wifi;
    private final Client client;
    private final Handler main = new Handler();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile Listener listener;
    private volatile boolean active, cancelled, submitting;
    private Future<?> operation;
    private Devices.Device device;
    private String setupSsid = "";

    Onboarding(Context context, Devices store, Client client, Listener listener) {
        this.store = store;
        this.client = client;
        this.listener = listener;
        wifi = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
    }

    boolean active() { return active; }
    boolean recoveryNeeded() { return store.preferences().getBoolean("onboarding_active", false); }

    static String ssid(WifiManager wifi) {
        WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
        String value = info == null ? null : info.getSSID();
        if (value == null || "<unknown ssid>".equals(value)) return "";
        return value.startsWith("\"") && value.endsWith("\"") ? value.substring(1, value.length() - 1) : value;
    }

    private String quote(String text) { return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

    void start(final ScanResult hotspot) {
        if (active) return;
        active = true;
        cancelled = false;
        setupSsid = hotspot.SSID;
        run(new Step() {
            @Override public void run() throws IOException, JSONException {
                if (wifi == null || !wifi.isWifiEnabled()) throw new IOException("Turn on Wi-Fi to add a device.");
                SharedPreferences preferences = store.preferences();
                if (!preferences.contains("previous_network") || !preferences.getBoolean("onboarding_active", false)) {
                    JSONArray enabled = new JSONArray();
                    List<WifiConfiguration> known = Build.VERSION.SDK_INT >= 29 ? null : wifi.getConfiguredNetworks();
                    if (known != null) for (WifiConfiguration item : known) {
                        if (item.status != WifiConfiguration.Status.DISABLED) enabled.put(item.networkId);
                    }
                    boolean alreadySetup = setupSsid.equals(ssid(wifi));
                    persist(preferences.edit().putInt("previous_network", alreadySetup ? -1 : wifi.getConnectionInfo().getNetworkId())
                            .putString("previous_ssid", alreadySetup ? "" : ssid(wifi))
                            .putString("previous_enabled", enabled.toString())
                            .putBoolean("onboarding_active", true));
                }
                progress("Connecting to your device...");
                if (!setupSsid.equals(ssid(wifi))) connect(hotspot);
                String id = waitForIdentity(90000);
                if (!id.endsWith(setupSsid.substring(setupSsid.length() - 6).toUpperCase(java.util.Locale.US))) {
                    throw new IOException("This hotspot does not match the device identity.");
                }
                Devices.Device known = store.find(id);
                device = known == null ? new Devices.Device(id, "EcoLogic " + id.substring(6), "", setupSsid) : known;
                device.hotspot = setupSsid;
                store.save(device);
                progress("Getting Wi-Fi networks...");
                final JSONObject networks = new JSONObject(client.get(AP, "/wifiList"));
                notifyCredentials(networks);
            }
        });
    }

    private void connect(ScanResult hotspot) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) { systemWifi(setupSsid); return; }
        if (hotspot.capabilities.contains("WEP") || hotspot.capabilities.contains("EAP")) {
            throw new IOException("This setup hotspot uses unsupported security.");
        }
        WifiConfiguration target = new WifiConfiguration();
        target.SSID = quote(setupSsid);
        target.BSSID = hotspot.BSSID;
        int highest = 0, original = 0;
        List<WifiConfiguration> known = wifi.getConfiguredNetworks();
        if (known != null) for (WifiConfiguration item : known) {
            highest = Math.max(highest, item.priority);
            if (target.SSID.equals(item.SSID)) { target.networkId = item.networkId; original = item.priority; }
        }
        target.priority = highest + 1;
        if (hotspot.capabilities.contains("WPA")) {
            target.preSharedKey = quote("12345678");
            target.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
        } else target.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
        int id = target.networkId == -1 ? wifi.addNetwork(target) : wifi.updateNetwork(target);
        if (id == -1) throw new IOException("Android could not join the device.");
        persist(store.preferences().edit().putInt("setup_network_id", id).putInt("setup_original_priority", original));
        int previous = store.preferences().getInt("previous_network", -1);
        wifi.disconnect();
        if (previous != -1 && previous != id && !wifi.disableNetwork(previous)) {
            Log.w("EcoLogic", "Android did not pause the previous Wi-Fi network.");
        }
        if (!wifi.enableNetwork(id, true) || !wifi.reconnect()) throw new IOException("Android could not connect to the setup Wi-Fi.");
    }

    private String waitForIdentity(long timeout) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        IOException last = null;
        while (!cancelled && SystemClock.elapsedRealtime() < deadline) {
            if (setupSsid.equals(ssid(wifi)) && client.wifiReady()) {
                try { return client.identity(AP, 1500); }
                catch (IOException e) { last = e; }
            }
            pause(1000);
        }
        if (cancelled) throw new IOException("Setup cancelled.");
        throw new IOException("Could not reach the device. Check that it is powered on and uses setup password 12345678.", last);
    }

    private void notifyCredentials(final JSONObject networks) {
        main.post(new Runnable() {
            @Override public void run() {
                Listener current = listener;
                if (current != null && !cancelled) current.credentials(device, networks,
                        store.preferences().getString("previous_ssid", ""));
            }
        });
    }

    void submit(final String home, final String password) {
        final String form = Protocol.wifiForm(home, password, false);
        if (!active || submitting) return;
        submitting = true;
        run(new Step() {
            @Override public void run() throws IOException, JSONException {
                if (store.preferences().getInt("previous_network", -1) == -1) selectReturnNetwork(home, password);
                progress("Connecting your device to " + home + "...");
                client.provisionWifi(AP, device.id, form);
                long deadline = SystemClock.elapsedRealtime() + 45000;
                String address = "";
                IOException last = null;
                while (!cancelled && SystemClock.elapsedRealtime() < deadline) {
                    pause(2000);
                    try {
                        if (!device.id.equals(client.identity(AP, 1500))) throw new IOException("A different device answered.");
                        JSONObject state = new JSONObject(client.request(AP, "/wifiList", null, null, null, 4000, false));
                        String ip = state.optString("WiFilocalIP", "");
                        if (!ip.isEmpty() && !"0.0.0.0".equals(ip)) { address = Protocol.localBase(ip); break; }
                    } catch (IOException e) { last = e; }
                }
                if (address.isEmpty() && !cancelled) {
                    throw new IOException("The device did not join " + home + ". Check the Wi-Fi password and try again.", last);
                }
                if (!address.isEmpty()) { device.address = address; store.save(device); }
                finish(null);
            }
        });
    }

    private void selectReturnNetwork(String home, String password) throws IOException {
        int id = -1;
        if (Build.VERSION.SDK_INT < 29) {
            List<WifiConfiguration> known = wifi.getConfiguredNetworks();
            if (known != null) for (WifiConfiguration item : known) {
                if (quote(home).equals(item.SSID)) id = item.networkId;
            }
            if (id == -1) {
                WifiConfiguration target = new WifiConfiguration();
                target.SSID = quote(home);
                target.preSharedKey = quote(password);
                target.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
                id = wifi.addNetwork(target);
                if (id == -1) throw new IOException("Android could not save the home Wi-Fi connection.");
            }
        }
        persist(store.preferences().edit().putInt("previous_network", id).putString("previous_ssid", home));
    }

    void recover() {
        if (active || !recoveryNeeded()) return;
        active = true;
        cancelled = false;
        operation = worker.submit(new Runnable() {
            @Override public void run() { finish(null); }
        });
    }

    void cancel() {
        if (!active || cancelled) return;
        cancelled = true;
        if (!submitting && operation != null) operation.cancel(true);
        operation = worker.submit(new Runnable() {
            @Override public void run() { if (active) finish(null); }
        });
    }

    void detach() {
        listener = null;
        cancel();
        worker.shutdown();
    }

    private void run(final Step step) {
        operation = worker.submit(new Runnable() {
            @Override public void run() {
                try { step.run(); }
                catch (IOException e) { finish(cancelled ? null : e.getMessage()); }
                catch (JSONException e) { finish("The device returned invalid data: " + e.getMessage()); }
                catch (IllegalArgumentException e) { finish(e.getMessage()); }
                catch (SecurityException e) { finish("Android blocked Wi-Fi setup: " + e.getMessage()); }
            }
        });
    }

    private void finish(String failure) {
        if (!active) return;
        Thread.interrupted();
        progress("Reconnecting to your Wi-Fi...");
        try { restore(); }
        catch (IOException e) { failure = (failure == null ? "" : failure + "\n") + e.getMessage(); }
        catch (JSONException e) { failure = "Could not read the previous Wi-Fi connection: " + e.getMessage(); }
        catch (SecurityException e) { failure = "Android blocked reconnection: " + e.getMessage(); }
        active = false;
        submitting = false;
        final String error = failure;
        final Devices.Device added = cancelled ? null : device;
        main.post(new Runnable() {
            @Override public void run() {
                Listener current = listener;
                if (current != null) current.finished(added, error);
            }
        });
    }

    private void restore() throws IOException, JSONException {
        SharedPreferences preferences = store.preferences();
        String home = preferences.getString("previous_ssid", "");
        int previous = preferences.getInt("previous_network", -1);
        int setup = preferences.getInt("setup_network_id", -1);
        List<WifiConfiguration> known = Build.VERSION.SDK_INT >= 29 ? null : wifi.getConfiguredNetworks();
        if (known != null) for (WifiConfiguration item : known) {
            if (item.networkId == setup && setup != previous) {
                item.priority = preferences.getInt("setup_original_priority", 0);
                if (wifi.updateNetwork(item) == -1) throw new IOException("Could not restore Wi-Fi preferences.");
            }
        }
        if (!home.isEmpty() && (!home.equals(ssid(wifi)) || !client.wifiReady())) {
            if (Build.VERSION.SDK_INT >= 29 || previous == -1) systemWifi(home);
            else {
                WifiConfiguration target = null;
                int highest = 0;
                if (known != null) for (WifiConfiguration item : known) {
                    highest = Math.max(highest, item.priority);
                    if (item.networkId == previous) target = item;
                }
                if (target == null) throw new IOException("Your home Wi-Fi is no longer saved in Android.");
                target.priority = highest + 1;
                if (wifi.updateNetwork(target) == -1) throw new IOException("Could not select the home Wi-Fi.");
                wifi.disconnect();
                if (setup != -1 && setup != previous && !wifi.disableNetwork(setup)) {
                    Log.w("EcoLogic", "Android did not pause the setup Wi-Fi network.");
                }
                if (!wifi.enableNetwork(previous, true) || !wifi.reconnect()) throw new IOException("Could not reconnect to " + home + ".");
            }
            long deadline = SystemClock.elapsedRealtime() + 60000;
            while (SystemClock.elapsedRealtime() < deadline && !(home.equals(ssid(wifi)) && client.wifiReady())) pause(1000);
            if (!(home.equals(ssid(wifi)) && client.wifiReady())) {
                throw new IOException("Could not reconnect to " + home + ". Choose it in Android Wi-Fi settings.");
            }
        }
        if (Build.VERSION.SDK_INT < 29) {
            JSONArray enabled = new JSONArray(preferences.getString("previous_enabled", "[]"));
            for (int i = 0; i < enabled.length(); i++) {
                if (!wifi.enableNetwork(enabled.getInt(i), false)) Log.w("EcoLogic", "Could not restore a saved network's enabled state.");
            }
        }
        persist(preferences.edit().remove("onboarding_active").remove("previous_network").remove("previous_ssid")
                .remove("previous_enabled").remove("setup_network_id").remove("setup_original_priority"));
    }

    private void progress(final String text) {
        main.post(new Runnable() {
            @Override public void run() { Listener current = listener; if (current != null) current.progress(text); }
        });
    }

    private void systemWifi(final String network) {
        main.post(new Runnable() {
            @Override public void run() { Listener current = listener; if (current != null) current.systemWifi(network); }
        });
    }

    private void pause(long millis) throws IOException {
        try { Thread.sleep(millis); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Setup interrupted.", e); }
    }

    private void persist(SharedPreferences.Editor editor) throws IOException {
        if (!editor.commit()) throw new IOException("Could not save Wi-Fi recovery information on this phone.");
    }
}
