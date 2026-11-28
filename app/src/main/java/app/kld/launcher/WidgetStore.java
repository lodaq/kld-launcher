package app.kld.launcher;

import android.content.Context;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class WidgetStore {
    private static final String AZKAR = "duas-azkar";

    static JSONArray nodes(Context context) {
        try { return new JSONArray(context.getSharedPreferences("widgets", 0).getString("nodes", "[]")); }
        catch (JSONException e) { throw new IllegalStateException("Invalid widgets", e); }
    }

    static List<JSONObject> children(Context context, String parent, List<JSONObject> collections) {
        List<JSONObject> result = new ArrayList<>();
        JSONArray nodes = nodes(context);
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (node != null && parent.equals(node.optString("parent"))) result.add(node);
        }
        for (JSONObject item : collections) {
            if (parent.equals(item.optString("parent"))) result.add(item);
        }
        try {
            applyOrder(result, new JSONArray(context.getSharedPreferences("widgets", 0)
                    .getString("order:" + parent, "[]")));
        } catch (JSONException e) { throw new IllegalStateException("Invalid widget order", e); }
        return result;
    }

    static void applyOrder(List<JSONObject> widgets, JSONArray ids) {
        HashMap<String, Integer> positions = new HashMap<>();
        for (int i = 0; i < ids.length(); i++) positions.putIfAbsent(ids.optString(i), i);
        widgets.sort(java.util.Comparator.comparingInt(item ->
                positions.getOrDefault(item.optString("id"), Integer.MAX_VALUE)));
    }

    static void saveOrder(Context context, String parent, List<JSONObject> widgets) {
        JSONArray ids = new JSONArray();
        for (JSONObject item : widgets) ids.put(item.optString("id"));
        context.getSharedPreferences("widgets", 0).edit().putString("order:" + parent, ids.toString()).apply();
    }

    static JSONObject node(Context context, String id) {
        JSONArray nodes = nodes(context);
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (node != null && id.equals(node.optString("id"))) return node;
        }
        return null;
    }

    static JSONObject create(String type, String title, String parent) {
        JSONObject node = new JSONObject();
        ReminderDelivery.put(node, "id", UUID.randomUUID().toString());
        ReminderDelivery.put(node, "type", type);
        ReminderDelivery.put(node, "title", title);
        ReminderDelivery.put(node, "parent", parent);
        return node;
    }

    static void save(Context context, JSONObject item) {
        JSONArray result = new JSONArray();
        JSONArray old = nodes(context);
        boolean found = false;
        for (int i = 0; i < old.length(); i++) {
            JSONObject node = old.optJSONObject(i);
            if (node == null) continue;
            if (node.optString("id").equals(item.optString("id"))) { result.put(item); found = true; }
            else result.put(node);
        }
        if (!found) result.put(item);
        context.getSharedPreferences("widgets", 0).edit().putString("nodes", result.toString()).apply();
    }

    static boolean descendant(JSONArray nodes, String candidate, String ancestor) {
        for (int step = 0; step <= nodes.length() && !candidate.isEmpty(); step++) {
            if (candidate.equals(ancestor)) return true;
            String parent = "";
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject item = nodes.optJSONObject(i);
                if (item != null && candidate.equals(item.optString("id"))) parent = item.optString("parent");
            }
            candidate = parent;
        }
        return false;
    }

    static void delete(Context context, JSONObject deleted) {
        String id = deleted.optString("id"), parent = deleted.optString("parent");
        JSONArray result = new JSONArray(), old = nodes(context);
        for (int i = 0; i < old.length(); i++) {
            JSONObject node = old.optJSONObject(i);
            if (node == null || id.equals(node.optString("id"))) continue;
            if (id.equals(node.optString("parent"))) ReminderDelivery.put(node, "parent", parent);
            result.put(node);
        }
        android.content.SharedPreferences.Editor collections = ReminderDelivery.store(context).edit();
        for (JSONObject item : ReminderDelivery.all(context)) {
            if (!id.equals(item.optString("parent"))) continue;
            ReminderDelivery.put(item, "parent", parent);
            collections.putString(item.optString("id"), item.toString());
        }
        collections.apply();
        context.getSharedPreferences("widgets", 0).edit().putString("nodes", result.toString()).apply();
    }

    static void initialize(Context context) {
        if (context.getSharedPreferences("widgets", 0).getBoolean("initialized", false)) return;
        try {
            JSONArray collections = CollectionStore.load(context);
            if (collections.length() > 0) {
                JSONObject group = create("group", "Duas & Azkar", "");
                ReminderDelivery.put(group, "id", AZKAR);
                save(context, group);
                importCollections(context, collections, AZKAR, true);
            }
            save(context, create("prayer", "Prayer times", ""));
            context.getSharedPreferences("widgets", 0).edit().putBoolean("initialized", true).apply();
            PrayerTimes.schedule(context);
        } catch (JSONException e) { throw new IllegalStateException("Cannot migrate collections", e); }
    }

    static void importCollections(Context context, JSONArray incoming, String parent, boolean migrate) throws JSONException {
        android.content.SharedPreferences.Editor edit = ReminderDelivery.store(context).edit();
        long created = System.currentTimeMillis();
        for (int i = 0; i < incoming.length(); i++) {
            JSONObject source = incoming.getJSONObject(i);
            String id = UUID.nameUUIDFromBytes(("collection:" + source.get("id")).getBytes(StandardCharsets.UTF_8)).toString();
            JSONObject item = ReminderDelivery.get(context, id);
            if (item == null) {
                item = ReminderDelivery.create();
                ReminderDelivery.put(item, "id", id);
                ReminderDelivery.put(item, "created", created + i);
                ReminderDelivery.put(item, "parent", parent);
                String mode = "off";
                if (migrate && PrayerTimes.store(context).getBoolean("azkar_reminders", true)) {
                    if (source.getString("title").equals("أذكار الصباح")) mode = "fajr";
                    if (source.getString("title").equals("أذكار المساء")) mode = "maghrib";
                }
                ReminderDelivery.put(item, "reminderMode", mode);
                ReminderDelivery.put(item, "offset", 5);
            }
            JSONArray details = source.getJSONArray("entries"), texts = new JSONArray();
            for (int j = 0; j < details.length(); j++) texts.put(details.getJSONObject(j).getString("arabic"));
            ReminderDelivery.put(item, "title", source.getString("title"));
            ReminderDelivery.put(item, "entries", texts);
            ReminderDelivery.put(item, "details", details);
            edit.putString(id, item.toString());
        }
        edit.apply();
        ReminderDelivery.refresh(context, false);
        PrayerTimes.schedule(context);
    }
}
