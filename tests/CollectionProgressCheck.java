package app.kld.launcher;

import org.json.JSONArray;
import org.json.JSONObject;

public final class CollectionProgressCheck {
    public static void main(String[] args) throws Exception {
        JSONObject item = new JSONObject().put("entries", new JSONArray().put("same text").put("same text"))
                .put("details", new JSONArray().put(new JSONObject().put("repeatCount", 3)).put(new JSONObject()));
        check(CollectionProgress.remaining(item, 0, 100) == 3, "Initial repeat count");
        CollectionProgress.readOnce(item, 0, 100);
        check(CollectionProgress.remaining(item, 0, 200) == 2, "Carry partial daily progress across reminders");
        check(CollectionProgress.remaining(item, 1, 200) == 1, "Duplicate text has independent progress");
        CollectionProgress.readOnce(item, 0, 200);
        CollectionProgress.readOnce(item, 0, 300);
        CollectionProgress.readOnce(item, 0, 300);
        check(CollectionProgress.remaining(item, 0, 300) == 0, "Stop at zero");
        check(!CollectionProgress.allRead(item, 300), "Other entry unfinished");
        CollectionProgress.readOnce(item, 1, 300);
        check(CollectionProgress.allRead(item, 400), "Completed collection stays complete across reminders");
        item.put("readKey", "day:old");
        CollectionProgress.read(item, 0, 400, true);
        check(CollectionProgress.remaining(item, 0, 400) == 0, "Finish all repetitions");
        item.put("readKey", "day:old");
        check(CollectionProgress.remaining(item, 0, 400) == 3, "New day resets repeats");
        item.put("stopForDay", false);
        CollectionProgress.readOnce(item, 0, 500);
        check(CollectionProgress.remaining(item, 0, 500) == 2, "Occurrence progress when daily stop disabled");
        check(CollectionProgress.remaining(item, 0, 600) == 3, "Next occurrence repeats when disabled");
        CollectionProgress.readOnce(item, 0, 0);
        check(CollectionProgress.remaining(item, 0, 0) == 2, "Unscheduled collections support daily progress");
        System.out.println("PASS: repeats, duplicate entries, daily carryover/reset, completion, optional occurrence reset, unscheduled collections");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
