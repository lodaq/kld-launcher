package app.kld.launcher;

import android.content.Context;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class CollectionStore {
    static JSONArray load(Context context) throws JSONException {
        return new JSONArray(context.getSharedPreferences("collections", 0).getString("data", "[]"));
    }

    static JSONArray validate(String text) throws JSONException {
        JSONArray collections = new JSONObject(text).getJSONArray("collections");
        if (collections.length() == 0 || collections.length() > 200) throw new JSONException("Collection count");
        HashSet<String> ids = new HashSet<>();
        for (int i = 0; i < collections.length(); i++) {
            JSONObject collection = collections.getJSONObject(i);
            String id = collection.get("id").toString();
            collection.put("id", id);
            if (id.trim().isEmpty() || !ids.add(id) || collection.getString("title").trim().isEmpty())
                throw new JSONException("Collection identity");
            JSONArray entries = collection.getJSONArray("entries");
            if (entries.length() == 0 || entries.length() > 1000 || collection.getInt("count") != entries.length())
                throw new JSONException("Entry count");
            for (int j = 0; j < entries.length(); j++) {
                JSONObject entry = entries.getJSONObject(j);
                if (entry.getString("arabic").trim().isEmpty() || entry.getInt("repeatCount") < 1)
                    throw new JSONException("Entry");
                JSONArray sources = entry.getJSONArray("sourceReference");
                for (int k = 0; k < sources.length(); k++) sources.getString(k);
            }
        }
        return collections;
    }

    static JSONArray merge(JSONArray existing, JSONArray incoming) throws JSONException {
        JSONArray result = new JSONArray();
        HashSet<String> replaced = new HashSet<>();
        for (int i = 0; i < incoming.length(); i++) replaced.add(incoming.getJSONObject(i).getString("id"));
        for (int i = 0; i < incoming.length(); i++) result.put(incoming.getJSONObject(i));
        for (int i = 0; i < existing.length(); i++) {
            JSONObject item = existing.getJSONObject(i);
            if (!replaced.contains(item.getString("id"))) result.put(item);
        }
        return result;
    }
}
