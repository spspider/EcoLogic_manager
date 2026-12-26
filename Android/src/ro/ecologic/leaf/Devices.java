package ro.ecologic.leaf;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

final class Devices {
    static final class Device {
        final String id;
        String name;
        String address;
        String hotspot;
        Device(String id, String name, String address, String hotspot) {
            this.id = Protocol.deviceId(id);
            this.name = name;
            this.address = address;
            this.hotspot = hotspot;
        }
    }

    private final SharedPreferences preferences;
    Devices(Context context) { this(context.getSharedPreferences("ecologic", Context.MODE_PRIVATE)); }
    Devices(SharedPreferences preferences) { this.preferences = preferences; }
    SharedPreferences preferences() { return preferences; }

    List<Device> all() {
        List<Device> result = new ArrayList<Device>();
        try {
            JSONArray array = new JSONArray(preferences.getString("devices", "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject value = array.getJSONObject(i);
                result.add(new Device(value.getString("id"), value.getString("name"),
                        value.getString("address"), value.optString("hotspot", "")));
            }
            return result;
        } catch (JSONException e) {
            throw new IllegalStateException("Saved device list is damaged; no devices were overwritten.", e);
        }
    }

    Device find(String id) {
        for (Device device : all()) if (device.id.equals(id)) return device;
        return null;
    }

    void save(Device device) {
        List<Device> devices = all();
        boolean replaced = false;
        for (int i = 0; i < devices.size(); i++) {
            if (devices.get(i).id.equals(device.id)) {
                devices.set(i, device);
                replaced = true;
                break;
            }
        }
        if (!replaced) devices.add(device);
        write(devices);
    }

    void remove(String id) {
        List<Device> kept = new ArrayList<Device>();
        for (Device device : all()) if (!device.id.equals(id)) kept.add(device);
        write(kept);
    }

    private void write(List<Device> devices) {
        JSONArray array = new JSONArray();
        try {
            for (Device device : devices) {
                JSONObject value = new JSONObject();
                value.put("id", device.id);
                value.put("name", device.name);
                value.put("address", device.address);
                value.put("hotspot", device.hotspot);
                array.put(value);
            }
        } catch (JSONException e) {
            throw new IllegalStateException("Cannot serialize device list.", e);
        }
        if (!preferences.edit().putString("devices", array.toString()).commit()) {
            throw new IllegalStateException("Could not save devices to phone storage.");
        }
    }
}
