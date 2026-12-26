package ro.ecologic.leaf;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.widget.RemoteViews;

public final class DeviceWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) update(context, manager, id);
    }

    static void update(Context context, AppWidgetManager manager, int widgetId) {
        Devices store = new Devices(context);
        SharedPreferences preferences = store.preferences();
        String deviceId = preferences.getString("widget_device_" + widgetId, "");
        Devices.Device device = store.find(deviceId);
        String label = device == null ? "Choose device"
                : preferences.getString("widget_label_" + widgetId, device.name);
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.device_widget);
        views.setTextViewText(R.id.widget_label, label);
        views.setTextViewText(R.id.widget_button, "Open");
        Intent launch = new Intent(context, MainActivity.class);
        launch.setData(Uri.parse("ecologic://widget/" + widgetId));
        launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (device != null) launch.putExtra("device_id", device.id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent action = PendingIntent.getActivity(context, widgetId, launch, flags);
        views.setOnClickPendingIntent(R.id.widget_button, action);
        manager.updateAppWidget(widgetId, views);
    }

    static void refresh(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, DeviceWidget.class));
        for (int id : ids) update(context, manager, id);
    }

    @Override public void onDeleted(Context context, int[] ids) {
        SharedPreferences.Editor edit = new Devices(context).preferences().edit();
        for (int id : ids) {
            edit.remove("widget_device_" + id);
            edit.remove("widget_label_" + id);
        }
        edit.apply();
    }
}
