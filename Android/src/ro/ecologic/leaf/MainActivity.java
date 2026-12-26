package ro.ecologic.leaf;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.DhcpInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class MainActivity extends Activity implements Onboarding.Listener {
    private static final int HOME = 0, ADD = 1, PANEL = 2, SETTINGS = 3, SETUP = 4;
    private final Handler handler = new Handler();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService scanner = Executors.newSingleThreadExecutor();
    private final LinkedHashMap<String, Devices.Device> online = new LinkedHashMap<String, Devices.Device>();
    private final ArrayList<ScanResult> hotspots = new ArrayList<ScanResult>();
    private Devices store;
    private Client client;
    private WifiManager wifi;
    private Onboarding onboarding;
    private LinearLayout root, body, header;
    private Ui.PullScroll scroll;
    private TextView title, status;
    private ProgressBar progress;
    private Ui.Icon back, add;
    private int screen = HOME, pageToken, scanToken;
    private boolean destroyed, resumed, scanning, requestedScan, autoAdd;
    private Future<?> scanJob;
    private PanelSession panel;
    private String sessionPassword = "", notice = "", network = "";

    private interface Job { void run() throws IOException, JSONException; }
    private static final class PanelSession {
        final Devices.Device device;
        final String base;
        final boolean remote;
        final int token;
        Dashboard view;
        int writes;
        boolean polling;
        PanelSession(Devices.Device device, String base, boolean remote, int token) {
            this.device = device; this.base = base; this.remote = remote; this.token = token;
        }
    }

    private final BroadcastReceiver networks = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction()) && requestedScan) {
                requestedScan = false;
                collectHotspots(true);
            } else if (WifiManager.NETWORK_STATE_CHANGED_ACTION.equals(intent.getAction())) {
                String current = networkKey();
                if (!current.equals(network)) {
                    network = current;
                    if (screen == HOME && !onboarding.active()) {
                        handler.removeCallbacks(networkRefresh);
                        handler.postDelayed(networkRefresh, 1500);
                    }
                }
            }
        }
    };
    private final Runnable networkRefresh = new Runnable() {
        @Override public void run() { if (screen == HOME && !onboarding.active()) refresh(); }
    };
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (resumed && screen == PANEL && panel != null) {
                readStatus(panel);
                handler.postDelayed(this, 3000);
            }
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new Devices(this);
        client = new Client(this);
        wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        onboarding = new Onboarding(this, store, client, this);
        makeLayout();
        IntentFilter filter = new IntentFilter(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        filter.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(networks, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(networks, filter);
        network = networkKey();
        if (onboarding.recoveryNeeded()) {
            page(SETUP, "Add device");
            onboarding.recover();
        } else openIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!onboarding.active()) openIntent(intent);
    }

    private void openIntent(Intent intent) {
        String id = intent.getStringExtra("device_id");
        Devices.Device device = id == null ? null : store.find(id);
        if (device != null) openPanel(device);
        else { home(); refresh(); }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        handler.removeCallbacks(poll);
        if (screen == PANEL && panel != null) handler.post(poll);
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(poll);
        if (panel != null && panel.view != null) panel.view.releaseAll();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (panel != null && panel.view != null) panel.view.releaseAll();
        destroyed = true;
        unregisterReceiver(networks);
        handler.removeCallbacksAndMessages(null);
        cancelScan();
        onboarding.detach();
        scanner.shutdownNow();
        io.shutdown();
        sessionPassword = "";
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (onboarding.active()) { onboarding.cancel(); progress("Reconnecting to your Wi-Fi..."); }
        else if (screen != HOME) { home(); refresh(); }
        else super.onBackPressed();
    }

    private int dp(int value) { return Ui.dp(this, value); }
    private void ui(final Runnable action) {
        runOnUiThread(new Runnable() {
            @Override public void run() { if (!destroyed) action.run(); }
        });
    }

    private void makeLayout() {
        root = Ui.column(this);
        root.setBackgroundColor(Color.WHITE);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Build.VERSION.SDK_INT >= 23 ? Color.WHITE : Ui.GREEN);
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override public android.view.WindowInsets onApplyWindowInsets(View view, android.view.WindowInsets insets) {
                    view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                            insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
                    return insets;
                }
            });
        }
        if (Build.VERSION.SDK_INT >= 23) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(8), dp(12), dp(8));
        back = new Ui.Icon(this, Ui.Icon.BACK, "Back");
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { onBackPressed(); }
        });
        header.addView(back, new LinearLayout.LayoutParams(dp(40), dp(48)));
        title = Ui.text(this, "Devices", 25, Ui.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setPadding(dp(12), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        add = new Ui.Icon(this, Ui.Icon.PLUS, "Add device");
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { showAdd(); }
        });
        header.addView(add, new LinearLayout.LayoutParams(dp(48), dp(48)));
        if (!ViewConfiguration.get(this).hasPermanentMenuKey()) {
            Ui.Icon more = new Ui.Icon(this, Ui.Icon.MORE, "More options");
            more.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { openOptionsMenu(); }
            });
            header.addView(more, new LinearLayout.LayoutParams(dp(44), dp(48)));
        }
        root.addView(header);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        if (Build.VERSION.SDK_INT >= 21) progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(-1, dp(2)));
        scroll = new Ui.PullScroll(this);
        scroll.setContentDescription("Devices. Pull down to refresh.");
        body = Ui.column(this);
        body.setPadding(dp(20), dp(12), dp(20), dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        status = Ui.text(this, "", 13, Ui.MUTED);
        status.setPadding(dp(24), dp(10), dp(24), dp(14));
        status.setVisibility(View.GONE);
        root.addView(status);
    }

    private void page(int next, String heading) {
        if (panel != null && panel.view != null) panel.view.releaseAll();
        panel = null;
        handler.removeCallbacks(poll);
        if (next != HOME) cancelScan();
        screen = next;
        pageToken++;
        title.setText(heading);
        back.setVisibility(next == HOME ? View.GONE : View.VISIBLE);
        add.setVisibility(next == HOME ? View.VISIBLE : View.GONE);
        body.removeAllViews();
        status("", false);
        loading(false);
        scroll.onRefresh(next == HOME ? new Runnable() {
            @Override public void run() { notice = ""; refresh(); }
        } : next == ADD ? new Runnable() {
            @Override public void run() { scanHotspots(); }
        } : null);
        scroll.post(new Runnable() { @Override public void run() { scroll.scrollTo(0, 0); } });
        invalidateOptionsMenu();
    }

    private void status(String text, boolean error) {
        status.setText(text);
        status.setTextColor(error ? 0xffb33e35 : Ui.MUTED);
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }
    private void loading(boolean value) { progress.setVisibility(value ? View.VISIBLE : View.INVISIBLE); }
    private boolean remote() { return store.preferences().getBoolean("remote", false); }
    private String server() { return store.preferences().getString("server", "https://ecologic.go.ro"); }
    private String username() { return store.preferences().getString("username", ""); }
    private String networkKey() { return Onboarding.ssid(wifi) + ":" + (wifi == null ? 0 : wifi.getConnectionInfo().getIpAddress()); }

    private void empty(String heading, String hint) {
        LinearLayout placeholder = Ui.column(this);
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setPadding(dp(16), dp(100), dp(16), dp(64));
        placeholder.addView(new Ui.Icon(this, Ui.Icon.LEAF, ""), new LinearLayout.LayoutParams(dp(64), dp(64)));
        TextView text = Ui.text(this, heading, 18, Ui.INK);
        text.setPadding(0, dp(20), 0, dp(8));
        text.setGravity(Gravity.CENTER);
        placeholder.addView(text);
        TextView sub = Ui.text(this, hint, 14, Ui.MUTED);
        sub.setGravity(Gravity.CENTER);
        placeholder.addView(sub);
        body.addView(placeholder, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout row(String name, String detail, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(14), 0, dp(14));
        Ui.touchBackground(row, Color.WHITE, 12);
        row.setOnClickListener(click);
        row.setFocusable(true);
        row.addView(new Ui.Icon(this, Ui.Icon.LEAF, ""), new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout labels = Ui.column(this);
        labels.setPadding(dp(14), 0, dp(8), 0);
        labels.addView(Ui.text(this, name, 17, Ui.INK));
        TextView sub = Ui.text(this, detail, 13, Ui.MUTED);
        sub.setPadding(0, dp(5), 0, 0);
        labels.addView(sub);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(new Ui.Icon(this, Ui.Icon.ARROW, ""), new LinearLayout.LayoutParams(dp(24), dp(40)));
        body.addView(row, new LinearLayout.LayoutParams(-1, -2));
        View divider = new View(this);
        divider.setBackgroundColor(Ui.LINE);
        body.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        return row;
    }

    private void home() { page(HOME, "Devices"); renderDevices(); }
    private void renderDevices() {
        if (screen != HOME) return;
        body.removeAllViews();
        if (online.isEmpty()) {
            empty(scanning ? "Looking for devices..." : "No devices found",
                    scanning ? "This can take a moment." : "Pull down to scan, or tap + to add one.");
        }
        for (final Devices.Device device : online.values()) {
            row(device.name, remote() ? "Remote" : device.address.replace("http://", ""), new View.OnClickListener() {
                @Override public void onClick(View view) { openPanel(device); }
            });
        }
    }

    private void cancelScan() {
        scanToken++;
        scanning = false;
        if (scanJob != null) scanJob.cancel(true);
    }

    private void refresh() {
        if (onboarding.active() || screen != HOME) return;
        cancelScan();
        final int token = scanToken;
        final String connection = networkKey();
        online.clear();
        if (remote()) { refreshRemote(token); return; }
        final DhcpInfo dhcp = wifi == null ? null : wifi.getDhcpInfo();
        if (dhcp == null || dhcp.ipAddress == 0) {
            renderDevices();
            status("Connect to Wi-Fi to find your devices.", true);
            return;
        }
        final int ip = Integer.reverseBytes(dhcp.ipAddress);
        int mask = dhcp.netmask == 0 ? 0xffffff00 : Integer.reverseBytes(dhcp.netmask) | 0xffffff00;
        final int first = ip & mask, last = first | ~mask;
        final LinkedHashSet<String> addresses = new LinkedHashSet<String>();
        for (Devices.Device saved : store.all()) if (!saved.address.isEmpty() && !Onboarding.AP.equals(saved.address)) addresses.add(saved.address);
        for (int candidate = first + 1; candidate < last; candidate++) if (candidate != ip) addresses.add("http://" + ipv4(candidate));
        scanning = true;
        loading(true);
        renderDevices();
        scanJob = scanner.submit(new Runnable() {
            @Override public void run() {
                final AtomicInteger missed = new AtomicInteger();
                ExecutorService probes = Executors.newFixedThreadPool(12);
                try {
                    for (final String address : addresses) probes.execute(new Runnable() {
                        @Override public void run() {
                            try {
                                final String id = client.identity(address, 800);
                                ui(new Runnable() {
                                    @Override public void run() {
                                        if (token != scanToken || !connection.equals(networkKey())) return;
                                        Devices.Device device = store.find(id);
                                        if (device == null) device = new Devices.Device(id, "EcoLogic " + id.substring(6), address, "");
                                        device.address = address;
                                        store.save(device);
                                        online.put(id, device);
                                        renderDevices();
                                    }
                                });
                            } catch (IOException expectedMiss) { missed.incrementAndGet(); }
                            catch (IllegalArgumentException notEcoLogic) { missed.incrementAndGet(); }
                        }
                    });
                    probes.shutdown();
                    if (!probes.awaitTermination(65, TimeUnit.SECONDS)) throw new IOException("Search timed out. Pull down to try again.");
                    Log.d("EcoLogic", "Discovery skipped " + missed.get() + " non-EcoLogic/unreachable endpoints.");
                    ui(new Runnable() {
                        @Override public void run() {
                            if (token != scanToken) return;
                            scanning = false;
                            loading(false);
                            if (!connection.equals(networkKey())) {
                                online.clear();
                                status("Wi-Fi changed. Pull down to search again.", true);
                            } else status(notice, !notice.isEmpty());
                            renderDevices();
                        }
                    });
                } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                catch (final IOException failure) {
                    ui(new Runnable() {
                        @Override public void run() {
                            if (token != scanToken) return;
                            scanning = false; loading(false); renderDevices(); status(failure.getMessage(), true);
                        }
                    });
                } finally { probes.shutdownNow(); }
            }
        });
    }

    private String ipv4(int value) {
        return ((value >>> 24) & 255) + "." + ((value >>> 16) & 255) + "." + ((value >>> 8) & 255) + "." + (value & 255);
    }

    private void refreshRemote(final int token) {
        scanning = true; loading(true); renderDevices();
        request(pageToken, new Job() {
            @Override public void run() throws IOException, JSONException {
                final JSONArray result = new JSONArray(remoteGet("/api/devices"));
                ui(new Runnable() {
                    @Override public void run() {
                        if (token != scanToken) return;
                        for (int i = 0; i < result.length(); i++) {
                            JSONObject item = result.optJSONObject(i);
                            if (item == null) { status("Invalid server device list.", true); continue; }
                            try {
                                String id = Protocol.deviceId(item.getString("device_id"));
                                Devices.Device saved = store.find(id);
                                String name = saved == null ? item.optString("device_name", "") : saved.name;
                                if (name.isEmpty()) name = "EcoLogic " + id.substring(6);
                                Devices.Device device = new Devices.Device(id, name, saved == null ? "" : saved.address,
                                        saved == null ? "" : saved.hotspot);
                                store.save(device);
                                online.put(id, device);
                            } catch (JSONException badEntry) { status(badEntry.getMessage(), true); }
                            catch (IllegalArgumentException badEntry) { status(badEntry.getMessage(), true); }
                        }
                        scanning = false; loading(false); renderDevices();
                    }
                });
            }
        });
    }

    private void request(final int token, final Job job) {
        io.execute(new Runnable() {
            @Override public void run() {
                try { job.run(); }
                catch (IOException failure) { failed(token, failure); }
                catch (JSONException failure) { failed(token, failure); }
                catch (IllegalArgumentException failure) { failed(token, failure); }
            }
        });
    }

    private void failed(final int token, final Exception failure) {
        Log.w("EcoLogic", "Request failed", failure);
        ui(new Runnable() {
            @Override public void run() {
                if (token == pageToken) {
                    loading(false); scanning = false;
                    status(failure.getMessage() == null ? "Could not connect. Try again." : failure.getMessage(), true);
                    if (screen == HOME) renderDevices();
                }
            }
        });
    }

    private String remoteGet(String path) throws IOException {
        return client.request(server(), path, null, username(), sessionPassword, 12000, false);
    }
    private void verify(PanelSession session) throws IOException {
        if (!session.device.id.equals(client.identity(session.base, 2000))) throw new IOException("Device address changed. Pull down on the device list to find it again.");
    }
    private String ajax(PanelSession session, int index, int value) throws IOException {
        String path = (session.remote ? "/api/ajax" : "/sendAJAX") + Protocol.ajax(index, value);
        return session.remote ? remoteGet(path + "&device_id=" + Protocol.encode(session.device.id))
                : client.request(session.base, path, null, null, null, 3000, false);
    }

    private void openPanel(final Devices.Device device) {
        page(PANEL, device.name);
        final PanelSession session = new PanelSession(device, device.address, remote(), pageToken);
        panel = session;
        loading(true);
        request(session.token, new Job() {
            @Override public void run() throws IOException, JSONException {
                if (!session.remote) {
                    if (session.base.isEmpty()) throw new IOException("This device is offline. Find it on your Wi-Fi first.");
                    verify(session);
                }
                final String raw = session.remote ? remoteGet("/api/pin_setup?device_id=" + Protocol.encode(device.id))
                        : client.get(session.base, "/pin_setup.txt");
                final JSONObject config = new JSONObject(raw);
                final JSONObject initial = new JSONObject(ajax(session, 127, 0));
                final JSONArray states = initial.getJSONArray("stat");
                ui(new Runnable() {
                    @Override public void run() {
                        if (panel != session || session.token != pageToken) return;
                        try {
                            session.view = new Dashboard(MainActivity.this, config, new Dashboard.Commands() {
                                @Override public void write(int index, int value) { send(session, index, value); }
                            });
                            if (initial.optInt("has_updates") == 1) status("Updating...", false);
                            else session.view.update(states);
                            body.addView(session.view, new LinearLayout.LayoutParams(-1, -2));
                            store.preferences().edit().putString("config_" + device.id, raw).apply();
                            loading(false);
                            scroll.onRefresh(new Runnable() { @Override public void run() { readStatus(session); } });
                            handler.removeCallbacks(poll);
                            handler.postDelayed(poll, 3000);
                        } catch (JSONException invalid) { status("Could not load device controls: " + invalid.getMessage(), true); loading(false); }
                    }
                });
            }
        });
    }

    private void readStatus(final PanelSession session) {
        if (session.polling || session.writes != 0 || session.view == null || session.view.holding()) return;
        session.polling = true;
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (!session.remote) verify(session);
                    final JSONObject result = new JSONObject(ajax(session, 127, 0));
                    final JSONArray values = result.getJSONArray("stat");
                    ui(new Runnable() {
                        @Override public void run() {
                            if (panel != session) return;
                            session.polling = false;
                            if (session.writes != 0 || session.view.holding()) return;
                            if (result.optInt("has_updates") == 1) status("Updating...", false);
                            else { session.view.update(values); status("", false); }
                        }
                    });
                } catch (IOException failure) { statusFailed(session, failure); }
                catch (JSONException failure) { statusFailed(session, failure); }
                catch (IllegalArgumentException failure) { statusFailed(session, failure); }
            }
        });
    }

    private void statusFailed(final PanelSession session, final Exception failure) {
        Log.w("EcoLogic", "Device status unavailable", failure);
        ui(new Runnable() {
            @Override public void run() {
                session.polling = false;
                if (panel == session) status("Can't reach this device. Pull down to retry.", true);
            }
        });
    }

    private void send(final PanelSession session, final int index, final int value) {
        session.writes++;
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (!session.remote) verify(session);
                    String raw = ajax(session, index, value);
                    final double confirmed = Double.parseDouble(raw.trim());
                    if (Double.isNaN(confirmed) || Double.isInfinite(confirmed)) throw new IOException("Invalid device response.");
                    ui(new Runnable() {
                        @Override public void run() {
                            session.writes--;
                            if (panel != session) return;
                            if (session.remote) status("Updating...", false);
                            else session.view.confirmed(index, confirmed);
                        }
                    });
                } catch (IOException failure) { commandFailed(session, index, failure); }
                catch (IllegalArgumentException failure) { commandFailed(session, index, failure); }
            }
        });
    }

    private void commandFailed(final PanelSession session, final int index, final Exception failure) {
        Log.e("EcoLogic", "Device command failed", failure);
        ui(new Runnable() {
            @Override public void run() {
                session.writes--;
                String message = "Could not update " + session.device.name + ". Check the device connection.";
                if (panel == session) { session.view.failed(index); status(message, true); }
                else Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void showAdd() {
        notice = "";
        page(ADD, "Add device");
        autoAdd = true;
        scanHotspots();
    }

    private void scanHotspots() {
        if (wifi == null || !wifi.isWifiEnabled()) {
            status("Turn on Wi-Fi to add a device.", true);
            startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION}, 1);
            return;
        }
        requestedScan = wifi.startScan();
        loading(requestedScan);
        collectHotspots(false);
        if (!requestedScan) status("Android paused scanning. Pull down to try again.", true);
        else handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (screen == ADD && requestedScan) {
                    requestedScan = false; loading(false); collectHotspots(false);
                    if (hotspots.isEmpty()) status("No setup Wi-Fi found. Check the device is powered on.", true);
                }
            }
        }, 12000);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 1 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) scanHotspots();
        else if (code == 1) status("Allow location access to find nearby setup devices.", true);
    }

    private void collectHotspots(boolean fresh) {
        if (screen != ADD || onboarding.active()) return;
        try {
            List<ScanResult> results = new ArrayList<ScanResult>(wifi.getScanResults());
            Collections.sort(results, new Comparator<ScanResult>() {
                @Override public int compare(ScanResult a, ScanResult b) { return b.level - a.level; }
            });
            hotspots.clear();
            Set<String> seen = new HashSet<String>();
            for (ScanResult result : results) if (Protocol.hotspot(result.SSID) && seen.add(result.SSID)) hotspots.add(result);
            if (fresh && autoAdd && hotspots.size() == 1) { beginSetup(hotspots.get(0)); return; }
            body.removeAllViews();
            if (hotspots.isEmpty()) empty("Looking for a new device", "Turn on your EcoLogic device nearby.");
            for (final ScanResult hotspot : hotspots) row(hotspot.SSID, "Tap to set up", new View.OnClickListener() {
                @Override public void onClick(View view) { beginSetup(hotspot); }
            });
            if (fresh) loading(false);
        } catch (SecurityException denied) { status("Android blocked scanning. Allow location and enable Location in phone settings.", true); loading(false); }
    }

    private void beginSetup(ScanResult hotspot) {
        autoAdd = false;
        requestedScan = false;
        page(SETUP, "Add device");
        onboarding.start(hotspot);
    }

    @Override public void progress(String message) {
        if (screen != SETUP) page(SETUP, "Add device");
        loading(true);
        body.removeAllViews();
        empty(message, "");
    }

    @Override public void credentials(Devices.Device device, JSONObject networks, String home) {
        loading(false);
        body.removeAllViews();
        TextView heading = Ui.text(this, "Connect to Wi-Fi", 24, Ui.INK);
        heading.setPadding(dp(4), dp(20), 0, dp(24));
        body.addView(heading);
        final AutoCompleteTextView ssid = new AutoCompleteTextView(this);
        styleInput(ssid, "Wi-Fi network", false);
        final ArrayList<String> names = new ArrayList<String>();
        JSONArray scans = networks.optJSONArray("scan");
        if (scans != null) for (int i = 0; i < scans.length(); i++) {
            String name = scans.optString(i);
            if (!name.isEmpty() && !Protocol.hotspot(name) && !names.contains(name)) names.add(name);
        }
        ssid.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_dropdown_item_1line, names));
        ssid.setThreshold(0);
        ssid.setText(home);
        ssid.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { ssid.showDropDown(); }
        });
        labelledInput("Wi-Fi network", ssid);
        final EditText password = new EditText(this);
        styleInput(password, "Password", true);
        labelledInput("Password", password);
        Button connect = Ui.primary(this, "Connect");
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(50));
        params.setMargins(0, dp(24), 0, 0);
        body.addView(connect, params);
        connect.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                try {
                    String home = ssid.getText().toString();
                    String secret = password.getText().toString();
                    Protocol.wifiForm(home, secret, false);
                    ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(password.getWindowToken(), 0);
                    password.setText("");
                    onboarding.submit(home, secret);
                } catch (IllegalArgumentException invalid) { password.setError(invalid.getMessage()); }
            }
        });
    }

    @Override public void finished(Devices.Device device, String error) {
        notice = error == null ? "" : error;
        DeviceWidget.refresh(this);
        home();
        refresh();
        if (error != null) status(error, true);
    }

    @Override public void systemWifi(String network) {
        status("Join " + network + " in Android Wi-Fi settings, then come back.", false);
        startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
    }

    private void styleInput(EditText field, String description, boolean secret) {
        field.setTextSize(16);
        field.setTextColor(Ui.INK);
        field.setSingleLine(true);
        field.setContentDescription(description);
        field.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        field.setSaveEnabled(!secret);
        field.setBackgroundDrawable(Ui.background(this, 0xfff5f7f5, 10));
        field.setPadding(dp(14), dp(10), dp(14), dp(10));
    }

    private void labelledInput(String name, EditText input) {
        TextView label = Ui.text(this, name, 13, Ui.MUTED);
        label.setPadding(dp(2), dp(18), 0, dp(8));
        body.addView(label);
        body.addView(input, new LinearLayout.LayoutParams(-1, dp(50)));
    }

    private void settings() {
        page(SETTINGS, "Settings");
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = Ui.text(this, "Remote access", 17, Ui.INK);
        modeRow.addView(label, new LinearLayout.LayoutParams(0, dp(56), 1));
        final Ui.Toggle mode = new Ui.Toggle(this);
        mode.setContentDescription("Remote access");
        mode.setChecked(remote());
        modeRow.addView(mode);
        body.addView(modeRow);
        final EditText origin = new EditText(this), user = new EditText(this), password = new EditText(this);
        styleInput(origin, "Server", false); origin.setText(server()); labelledInput("Server", origin);
        styleInput(user, "Username", false); user.setText(username()); labelledInput("Username", user);
        styleInput(password, "Password", true); password.setText(sessionPassword); labelledInput("Password", password);
        Button save = Ui.primary(this, "Save");
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(50));
        params.setMargins(0, dp(28), 0, 0);
        body.addView(save, params);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                try {
                    String base = Protocol.serverBase(origin.getText().toString());
                    String name = user.getText().toString().trim();
                    if (name.contains(":")) throw new IllegalArgumentException("Username cannot contain ':'.");
                    sessionPassword = password.getText().toString();
                    store.preferences().edit().putBoolean("remote", mode.isChecked()).putString("server", base).putString("username", name).apply();
                    notice = "";
                    home(); refresh();
                } catch (IllegalArgumentException invalid) { status(invalid.getMessage(), true); }
            }
        });
    }

    private void editDevice() {
        if (panel == null) return;
        final Devices.Device device = panel.device;
        LinearLayout form = Ui.column(this);
        form.setPadding(dp(20), dp(12), dp(20), dp(8));
        final EditText name = new EditText(this), address = new EditText(this);
        styleInput(name, "Device name", false); name.setText(device.name); form.addView(name);
        styleInput(address, "Device address", false); address.setText(device.address); form.addView(address);
        final AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Rename / address").setView(form)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override public void onShow(android.content.DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View view) {
                        try {
                            String nickname = name.getText().toString().trim();
                            if (nickname.isEmpty()) throw new IllegalArgumentException("Enter a device name.");
                            String entered = address.getText().toString().trim();
                            String base = entered.isEmpty() ? "" : Protocol.localBase(entered);
                            device.name = nickname; device.address = base; store.save(device);
                            DeviceWidget.refresh(MainActivity.this);
                            dialog.dismiss(); openPanel(device);
                        } catch (IllegalArgumentException invalid) { address.setError(invalid.getMessage()); }
                    }
                });
            }
        });
        dialog.show();
    }

    @Override public boolean onCreateOptionsMenu(Menu menu) { return true; }
    @Override public boolean onPrepareOptionsMenu(Menu menu) {
        menu.clear();
        if (onboarding.active()) menu.add(0, 4, 0, "Wi-Fi settings");
        else {
            if (screen == HOME) menu.add(0, 1, 0, "Refresh");
            if (screen == PANEL) menu.add(0, 3, 0, "Rename / address");
            if (screen == ADD) menu.add(0, 4, 0, "Wi-Fi settings");
            if (screen != SETTINGS) menu.add(0, 2, 1, "Settings");
        }
        return true;
    }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) { notice = ""; refresh(); }
        else if (item.getItemId() == 2) settings();
        else if (item.getItemId() == 3) editDevice();
        else if (item.getItemId() == 4) startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
        return true;
    }
}
