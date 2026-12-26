package ro.ecologic.leaf;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

public final class WidgetSetupActivity extends Activity {
    private int widgetId;
    private Devices store;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        widgetId = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return; }
        store = new Devices(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = Ui.column(this);
        content.setBackgroundColor(android.graphics.Color.WHITE);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        TextView title = Ui.text(this, "Choose a device", 24, Ui.INK);
        title.setPadding(0, 0, 0, padding);
        content.addView(title);
        List<Devices.Device> devices = store.all();
        if (devices.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No saved devices. Open EcoLogic Leaf, add a device, then add this widget again.");
            content.addView(empty);
        }
        for (final Devices.Device device : devices) {
            Button button = new Button(this);
            button.setText(device.name + "\n" + device.id);
            button.setTextColor(Ui.INK);
            button.setTextSize(16);
            Ui.touchBackground(button, android.graphics.Color.WHITE, 12);
            button.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { chooseLabel(device); }
            });
            content.addView(button);
        }
        scroll.addView(content);
        setContentView(scroll);
    }

    private void chooseLabel(final Devices.Device device) {
        final ArrayList<String> labels = new ArrayList<String>();
        labels.add(device.name);
        String raw = store.preferences().getString("config_" + device.id, "");
        if (!raw.isEmpty()) {
            try {
                JSONObject config = new JSONObject(raw);
                JSONArray widgets = config.getJSONArray("widget");
                JSONArray descriptions = config.getJSONArray("descr");
                int count = Math.min(config.optInt("numberChosed", widgets.length()), widgets.length());
                for (int i = 0; i < count; i++) {
                    String type = widgets.optString(i);
                    if ("1".equals(type) || "2".equals(type) || "toggle".equals(type) || "simple-btn".equals(type)) {
                        labels.add(device.name + ": " + descriptions.optString(i, "Button " + i));
                    }
                }
            } catch (JSONException e) {
                new AlertDialog.Builder(this).setTitle("Cannot read device controls")
                        .setMessage("Open this device in EcoLogic Leaf and try again. " + e.getMessage())
                        .setPositiveButton("OK", null).show();
                return;
            }
        }
        new AlertDialog.Builder(this).setTitle("Choose shortcut label")
                .setItems(labels.toArray(new String[labels.size()]), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface dialog, int which) {
                        store.preferences().edit().putString("widget_device_" + widgetId, device.id)
                                .putString("widget_label_" + widgetId, labels.get(which)).apply();
                        DeviceWidget.update(WidgetSetupActivity.this, AppWidgetManager.getInstance(WidgetSetupActivity.this), widgetId);
                        Intent result = new Intent();
                        result.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
                        setResult(RESULT_OK, result);
                        finish();
                    }
                }).show();
    }
}
