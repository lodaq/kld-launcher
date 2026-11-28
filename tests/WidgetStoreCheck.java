package app.kld.launcher;

import org.json.JSONArray;
import org.json.JSONObject;

public final class WidgetStoreCheck {
    public static void main(String[] args) throws Exception {
        JSONArray groups = new JSONArray()
                .put(new JSONObject().put("id", "azkar").put("parent", ""))
                .put(new JSONObject().put("id", "morning").put("parent", "azkar"))
                .put(new JSONObject().put("id", "daily").put("parent", "morning"))
                .put(new JSONObject().put("id", "other").put("parent", ""));
        if (!WidgetStore.descendant(groups, "azkar", "azkar")) throw new AssertionError("Self move");
        if (!WidgetStore.descendant(groups, "daily", "azkar")) throw new AssertionError("Nested cycle");
        if (WidgetStore.descendant(groups, "other", "azkar")) throw new AssertionError("Unrelated group");
        if (WidgetStore.descendant(groups, "", "azkar")) throw new AssertionError("Root move");
        groups.put(new JSONObject().put("id", "cycle-a").put("parent", "cycle-b"))
                .put(new JSONObject().put("id", "cycle-b").put("parent", "cycle-a"));
        if (WidgetStore.descendant(groups, "cycle-a", "absent")) throw new AssertionError("Invalid legacy cycle");
        java.util.List<JSONObject> widgets = new java.util.ArrayList<>();
        widgets.add(new JSONObject().put("id", "group").put("type", "group"));
        widgets.add(new JSONObject().put("id", "prayer").put("type", "prayer"));
        widgets.add(new JSONObject().put("id", "collection"));
        widgets.add(new JSONObject().put("id", "new"));
        JSONArray order = new JSONArray().put("deleted").put("collection").put("group").put("collection").put("prayer");
        WidgetStore.applyOrder(widgets, order);
        if (!widgets.get(0).getString("id").equals("collection")
                || !widgets.get(1).getString("id").equals("group")
                || !widgets.get(2).getString("id").equals("prayer")
                || !widgets.get(3).getString("id").equals("new"))
            throw new AssertionError("Mixed widget order, duplicate/stale IDs and new widget append");
        WidgetStore.applyOrder(widgets, new JSONArray());
        if (!widgets.get(0).getString("id").equals("collection")) throw new AssertionError("Stable default order");
        System.out.println("PASS: self/descendant moves blocked; root and unrelated moves allowed; corrupt cycle terminates; mixed order and new/deleted widgets");
    }
}
