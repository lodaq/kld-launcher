package app.kld.launcher;

import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

// Run with the Android SDK android.jar and org.json on the classpath; no test dependency in the APK.
public final class CollectionStoreCheck {
    public static void main(String[] args) throws Exception {
        String text = Files.readString(Path.of(args[0]));
        JSONArray imported = CollectionStore.validate(text);
        if (imported.length() != 27) throw new AssertionError("27 collections");
        int count = 0;
        for (int i = 0; i < imported.length(); i++) count += imported.getJSONObject(i).getInt("count");
        if (count != 320) throw new AssertionError("320 entries");
        JSONArray twice = CollectionStore.merge(imported, imported);
        if (!twice.toString().equals(imported.toString())) throw new AssertionError("Idempotent import");
        JSONObject unrelated = new JSONObject(imported.getJSONObject(0).toString()).put("id", "unrelated");
        JSONArray merged = CollectionStore.merge(new JSONArray().put(unrelated), imported);
        if (merged.length() != 28 || !merged.getJSONObject(27).getString("id").equals("unrelated"))
            throw new AssertionError("Preserve unrelated data");
        JSONObject invalid = new JSONObject(text);
        invalid.getJSONArray("collections").getJSONObject(26).put("count", -1);
        try {
            CollectionStore.validate(invalid.toString());
            throw new AssertionError("Reject invalid trailing collection");
        } catch (JSONException expected) { }
        invalid = new JSONObject(text);
        invalid.getJSONArray("collections").put(invalid.getJSONArray("collections").getJSONObject(0));
        try {
            CollectionStore.validate(invalid.toString());
            throw new AssertionError("Reject duplicate IDs");
        } catch (JSONException expected) { }
        System.out.println("PASS: 27 collections, 320 entries, idempotence, preservation, invalid count and duplicate rejection");
    }
}
