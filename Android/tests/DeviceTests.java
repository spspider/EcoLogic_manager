package ro.ecologic.leaf;

import android.app.Instrumentation;
import android.os.Bundle;
import android.widget.RemoteViews;

public final class DeviceTests extends Instrumentation {
    private int checks;
    private boolean networkTests;
    private String fixture;
    private void check(boolean value, String failure) {
        checks++;
        if (!value) throw new AssertionError(failure);
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        networkTests = arguments != null && "true".equals(arguments.getString("network"));
        fixture = arguments == null ? null : arguments.getString("fixture");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            check(!getContext().getPackageName().equals(getTargetContext().getPackageName()),
                    "Tests must not use the user's device registry");
            android.content.SharedPreferences testPreferences = getTargetContext()
                    .getSharedPreferences("ecologic-registry-tests", android.content.Context.MODE_PRIVATE);
            Devices store = new Devices(testPreferences);
            store.preferences().edit().clear().commit();
            check(store.all().isEmpty(), "New registry not empty");
            store.save(new Devices.Device("483FDAA9CB4B", "Kitchen", "", "ecologic_A9CB4B"));
            store.save(new Devices.Device("AABBCCA9CB4B", "Garden", "", "ecologic_A9CB4B"));
            check(store.all().size() == 2, "Same hotspot suffix must not merge full device IDs");
            store = new Devices(testPreferences);
            check(store.find("483FDAA9CB4B").name.equals("Kitchen"), "Device did not persist");
            check(store.find("AABBCCA9CB4B").name.equals("Garden"), "Second device did not persist");
            store.save(new Devices.Device("483FDAA9CB4B", "Kitchen renamed", "http://192.168.1.55", "ecologic_A9CB4B"));
            check(store.all().size() == 2, "Updating existing ID created a duplicate");
            check(store.find("483FDAA9CB4B").address.equals("http://192.168.1.55"), "LAN address did not update");
            store.remove("483FDAA9CB4B");
            check(store.find("483FDAA9CB4B") == null && store.all().size() == 1, "Forget removed wrong device");
            check(store.find("AABBCCA9CB4B").name.equals("Garden"), "Forget changed another device");
            final RemoteViews views = new RemoteViews(getTargetContext().getPackageName(), R.layout.device_widget);
            runOnMainSync(new Runnable() {
                @Override public void run() { views.apply(getTargetContext(), null); }
            });
            check(true, "Widget layout inflation failed");
            final android.app.Activity activity = startActivitySync(
                    new android.content.Intent(getTargetContext(), MainActivity.class)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
            final AssertionError[] uiFailure = new AssertionError[1];
            runOnMainSync(new Runnable() {
                @Override public void run() {
                    try {
                        android.view.View root = activity.getWindow().getDecorView();
                        check(findTextOrNull(root, "Preview") == null && findTextOrNull(root, "Your grove") == null
                                && findTextOrNull(root, "Menu") == null && findTextOrNull(root, "Settings") == null,
                                "Removed tabs/debug UI still visible");
                        check(findText(root, "Devices") != null, "Device list not the first screen");
                        testDashboard(activity);
                        testPull(activity);
                    } catch (AssertionError e) { uiFailure[0] = e; }
                    catch (org.json.JSONException e) { uiFailure[0] = new AssertionError(e); }
                    finally { activity.finish(); }
                }
            });
            if (uiFailure[0] != null) throw uiFailure[0];
            if (networkTests) testHttps();
            if (fixture != null) testProvisioning();
            store.preferences().edit().clear().commit();
            result.putString("stream", "PASS: " + checks + " registry, dashboard, gesture and transport checks.\n");
            finish(-1, result);
        } catch (AssertionError e) {
            result.putString("stream", "FAIL: " + e.getMessage() + "\n");
            finish(0, result);
        } catch (RuntimeException e) {
            result.putString("stream", "FAIL: " + e.getClass().getName() + ": " + e.getMessage() + "\n");
            finish(0, result);
        } catch (java.io.IOException e) {
            result.putString("stream", "FAIL: Network validation: " + e.getMessage() + "\n");
            finish(0, result);
        }
    }

    private void testDashboard(android.content.Context context) throws org.json.JSONException {
        org.json.JSONObject config = new org.json.JSONObject("{\"numberChosed\":6,"
                + "\"widget\":[\"toggle\",\"simple-btn\",3,5,6,4],"
                + "\"descr\":[\"Lamp\",\"Hold\",\"Brightness\",\"History\",\"Temperature\",\"Analog\"],"
                + "\"defaultVal\":[1,1,0,0,0,0]}");
        final java.util.ArrayList<String> writes = new java.util.ArrayList<String>();
        Dashboard view = new Dashboard(context, config, new Dashboard.Commands() {
            @Override public void write(int index, int value) { writes.add(index + ":" + value); }
        });
        view.update(new org.json.JSONArray("[0,1,512,23.5,\"NaN\",670]"));
        Ui.Toggle toggle = (Ui.Toggle) view.findViewWithTag("control:0");
        check(toggle.isChecked(), "Active-low relay rendered inverted");
        toggle.performClick();
        check(writes.get(0).equals("0:1") && !toggle.isEnabled(), "Toggle sent wrong raw value or failed to await acknowledgement");
        view.failed(0);
        check(toggle.isChecked() && toggle.isEnabled(), "Failed toggle did not restore confirmed state");
        view.confirmed(0, 1);
        check(!toggle.isChecked() && writes.size() == 1, "Status rendering sent an output command");
        android.view.View button = view.findViewWithTag("control:1");
        touch(button, android.view.MotionEvent.ACTION_DOWN, 10, 10);
        touch(button, android.view.MotionEvent.ACTION_CANCEL, 10, 10);
        check(writes.get(1).equals("1:0") && writes.get(2).equals("1:1") && !view.holding(),
                "Momentary cancel did not send correct active-low release");
        touch(button, android.view.MotionEvent.ACTION_DOWN, 10, 10);
        view.releaseAll();
        view.releaseAll();
        check(writes.size() == 5 && writes.get(4).equals("1:1"), "Leaving panel did not release once");
        android.widget.SeekBar slider = (android.widget.SeekBar) view.findViewWithTag("control:2");
        slider.layout(0, 0, 500, 100);
        touch(slider, android.view.MotionEvent.ACTION_DOWN, 250, 50);
        touch(slider, android.view.MotionEvent.ACTION_MOVE, 400, 50);
        touch(slider, android.view.MotionEvent.ACTION_CANCEL, 400, 50);
        check(writes.size() == 5 && !view.holding(), "Cancelled slider drag sent an output command");
        check(slider.getProgress() == 512, "Cancelled slider did not restore confirmed value");
        touch(slider, android.view.MotionEvent.ACTION_DOWN, 250, 50);
        check(view.holding(), "Polling would overwrite a slider while dragging");
        touch(slider, android.view.MotionEvent.ACTION_MOVE, 550, 50);
        touch(slider, android.view.MotionEvent.ACTION_UP, 550, 50);
        check(writes.get(5).equals("2:1024"), "Slider did not send maximum on release");
        view.confirmed(2, 1024);
        touch(slider, android.view.MotionEvent.ACTION_DOWN, 250, 50);
        touch(slider, android.view.MotionEvent.ACTION_MOVE, -50, 50);
        touch(slider, android.view.MotionEvent.ACTION_UP, -50, 50);
        check(writes.get(6).equals("2:0"), "Slider did not send minimum on release");
        check(((android.widget.TextView) view.findViewWithTag("reading:4")).getText().toString().equals("--"),
                "Missing sensor data silently became zero");
        view.update(new org.json.JSONArray("[1,1,512,24,26.25,670]"));
        check(((android.widget.TextView) view.findViewWithTag("reading:4")).getText().toString().equals("26.25"),
                "Live sensor value not rendered");
        check(writes.size() == 7, "Polling emitted output commands");
        try {
            new Dashboard(context, new org.json.JSONObject("{\"numberChosed\":2,\"widget\":[1],\"descr\":[\"A\"]}"),
                    new Dashboard.Commands() { @Override public void write(int index, int value) {} });
            throw new AssertionError("Incomplete controls allowed unsafe indices");
        } catch (org.json.JSONException expected) { checks++; }
        view.releaseAll();
    }

    private void testPull(android.content.Context context) {
        final int[] refresh = {0};
        Ui.PullScroll scroll = new Ui.PullScroll(context);
        scroll.addView(new android.widget.TextView(context), new android.widget.ScrollView.LayoutParams(500, 400));
        scroll.onRefresh(new Runnable() { @Override public void run() { refresh[0]++; } });
        scroll.measure(android.view.View.MeasureSpec.makeMeasureSpec(500, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY));
        scroll.layout(0, 0, 500, 800);
        touch(scroll, android.view.MotionEvent.ACTION_DOWN, 200, 30);
        touch(scroll, android.view.MotionEvent.ACTION_MOVE, 200, 210);
        touch(scroll, android.view.MotionEvent.ACTION_UP, 200, 300);
        check(refresh[0] == 1, "Downward swipe on short/empty list did not scan");
        touch(scroll, android.view.MotionEvent.ACTION_DOWN, 200, 30);
        touch(scroll, android.view.MotionEvent.ACTION_MOVE, 200, 60);
        touch(scroll, android.view.MotionEvent.ACTION_UP, 200, 70);
        check(refresh[0] == 1, "A short touch accidentally started discovery");
    }

    private void touch(android.view.View view, int action, float x, float y) {
        long now = android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent event = android.view.MotionEvent.obtain(now, now, action, x, y, 0);
        view.dispatchTouchEvent(event);
        event.recycle();
    }

    private void testProvisioning() throws java.io.IOException {
        Client client = new Client(getTargetContext());
        client.provisionWifi(fixture, "AABBCCDDEEFF", Protocol.wifiForm("Test & Garden", "test&pass+", false));
        check(client.get(fixture, "/result").contains("\"ok\": true"), "Wi-Fi form, reboot order or redirect handling incorrect");
        try {
            client.provisionWifi(fixture, "000000000000", Protocol.wifiForm("Test & Garden", "test&pass+", false));
            throw new AssertionError("Wi-Fi sent to mismatched identity");
        } catch (java.io.IOException expected) { check(expected.getMessage().contains("different device"), "Wrong identity failure"); }
        check(client.get(fixture, "/result").contains("\"ok\": true"), "Identity mismatch still sent credentials");
    }

    private void testHttps() throws java.io.IOException {
        Client client = new Client(getTargetContext());
        try {
            client.get("https://ecologic.go.ro", "/api/devices");
            throw new AssertionError("Server unexpectedly permitted an unauthenticated device list");
        } catch (java.io.IOException e) {
            check(e.getMessage().startsWith("Server login required"), "Verified server TLS failed: " + e.getMessage());
        }
        try {
            client.get("https://self-signed.badssl.com", "/");
            throw new AssertionError("Untrusted self-signed certificate was accepted");
        } catch (javax.net.ssl.SSLException expected) { checks++; }
        try {
            client.get("https://wrong.host.badssl.com", "/");
            throw new AssertionError("Wrong-host certificate was accepted");
        } catch (java.io.IOException expected) {
            check(expected.getMessage().contains("Hostname") && expected.getMessage().contains("not verified"),
                    "Wrong-host test failed for an unrelated network reason: " + expected.getMessage());
        }
    }

    private android.widget.TextView findText(android.view.View view, String text) {
        android.widget.TextView found = findTextOrNull(view, text);
        if (found != null) return found;
        throw new AssertionError("Missing UI text: " + text);
    }

    private android.widget.TextView findTextOrNull(android.view.View view, String text) {
        if (view instanceof android.widget.TextView
                && ((android.widget.TextView) view).getText().toString().equals(text)) return (android.widget.TextView) view;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.TextView found = findTextOrNull(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private android.widget.SeekBar findSlider(android.view.View view) {
        android.widget.SeekBar found = findSliderOrNull(view);
        if (found != null) return found;
        throw new AssertionError("Missing demo slider");
    }

    private android.widget.SeekBar findSliderOrNull(android.view.View view) {
        if (view instanceof android.widget.SeekBar) return (android.widget.SeekBar) view;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.SeekBar found = findSliderOrNull(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
}
