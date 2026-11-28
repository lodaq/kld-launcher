package app.kld.launcher;

import org.json.JSONArray;
import org.json.JSONObject;

final class CollectionProgress {
    static int remaining(JSONObject item, int index, long occurrence) {
        return remaining(item.optJSONArray("details"), counts(item, occurrence), index);
    }

    static JSONObject counts(JSONObject item, long occurrence) {
        JSONObject counts = item.optJSONObject("readCounts");
        return counts != null && progressKey(item, occurrence).equals(item.optString("readKey")) ? counts : null;
    }

    static int remaining(JSONArray details, JSONObject counts, int index) {
        JSONObject detail = details == null ? null : details.optJSONObject(index);
        int total = detail == null ? 1 : Math.max(1, detail.optInt("repeatCount", 1));
        return counts == null ? total : Math.max(0, total - counts.optInt(Integer.toString(index)));
    }

    static String progressKey(JSONObject item, long occurrence) {
        return item.optBoolean("stopForDay", true) || occurrence == 0
                ? "day:" + ReminderSchedule.day(System.currentTimeMillis(), java.util.TimeZone.getDefault())
                : "due:" + occurrence;
    }

    static void readOnce(JSONObject item, int index, long occurrence) {
        read(item, index, occurrence, false);
    }

    static void read(JSONObject item, int index, long occurrence, boolean finish) {
        if (remaining(item, index, occurrence) == 0) return;
        try {
            String key = progressKey(item, occurrence);
            if (!key.equals(item.optString("readKey"))) {
                item.put("readKey", key);
                item.put("readCounts", new JSONObject());
            }
            JSONObject counts = item.getJSONObject("readCounts");
            String entry = Integer.toString(index);
            counts.put(entry, counts.optInt(entry) + (finish ? remaining(item, index, occurrence) : 1));
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }

    static boolean allRead(JSONObject item, long occurrence) {
        JSONArray entries = item.optJSONArray("entries");
        if (entries == null || entries.length() == 0) return false;
        JSONObject counts = counts(item, occurrence);
        if (counts == null || counts.length() < entries.length()) return false;
        JSONArray details = item.optJSONArray("details");
        for (int i = 0; i < entries.length(); i++) if (remaining(details, counts, i) > 0) return false;
        return true;
    }

}
