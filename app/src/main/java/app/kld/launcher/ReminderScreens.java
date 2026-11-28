package app.kld.launcher;

import android.Manifest;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.json.JSONArray;
import org.json.JSONObject;

final class ReminderScreens {
    private static final int LIST = 0, READ = 1, EDIT = 2, SCHEDULE = 3, REPEAT = 4, EARLY = 5, TIMES = 6,
            PRAYER_TIMES = 7, NODE_EDIT = 8, REORDER = 9, LOADING = 10;
    private final MainActivity activity;
    private int page;
    private String parent = "", prayerWidget = "";
    private JSONObject nodeDraft;
    private final List<JSONObject> details = new ArrayList<>();
    private JSONObject draft;
    private JSONObject rule;
    private final List<String> entries = new ArrayList<>();
    private String reading;
    private long occurrence;
    private ScrollView scroll, busyScroll;
    private boolean widgetsReady;
    private TextView error;
    private EditText lastField;
    private LocationListener locationListener;
    private boolean locationRequested;

    ReminderScreens(MainActivity activity) {
        this.activity = activity;
    }

    void list() {
        if (!widgetsReady) {
            if (page == LOADING && activity.isShowingReminderScreen()) return;
            page = LOADING;
            LinearLayout items = screen("Widgets", "Back to App list", this::leaveGroup, null, 0, null);
            TextView status = body(items, "Loading widgets…");
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            ScrollView loadingScreen = scroll;
            Context context = activity.getApplicationContext();
            ReminderDelivery.runInBackground(() -> {
                boolean initialized = false;
                try {
                    WidgetStore.initialize(context);
                    initialized = true;
                } catch (IllegalStateException failure) {
                    android.util.Log.e("ReminderScreens", "Couldn't load widgets", failure);
                }
                boolean ready = initialized;
                activity.runOnUiThread(() -> {
                    widgetsReady = ready;
                    if (scroll != loadingScreen || !activity.isShowingReminderScreen()) return;
                    if (ready) list();
                    else {
                        page = LIST;
                        status.setText("Couldn't load widgets.");
                        row(items, "Retry", "", this::list);
                    }
                });
            });
            return;
        }
        page = LIST;
        draft = null;
        reading = null;
        JSONObject group = WidgetStore.node(activity, parent);
        if (!parent.isEmpty() && group == null) parent = "";
        String title = group == null ? "Widgets" : group.optString("title");
        LinearLayout items = screen(title, parent.isEmpty() ? "Back to App list" : "Back to parent group",
                this::leaveGroup, "Add widget", R.drawable.ic_page_add, this::addWidget);
        if (group != null) {
            row(items, "Group settings", "", () -> editNode(group));
        }
        List<JSONObject> collections = ReminderDelivery.all(activity);
        List<JSONObject> widgets = WidgetStore.children(activity, parent, collections);
        if (widgets.size() > 1) row(items, "Reorder widgets", "", this::reorder);
        for (JSONObject item : widgets) {
            String type = item.optString("type", "collection");
            JSONArray texts = item.optJSONArray("entries");
            String mode = item.optString("reminderMode", "schedule");
            String status = type.equals("group") ? "Group" : type.equals("prayer") ? "Prayer times"
                    : (texts == null ? 0 : texts.length()) + " entries";
            if (type.equals("collection")) {
                if (mode.equals("schedule")) status += " · " + scheduleSummary(item.optJSONObject("schedule"));
                else if (!mode.equals("off")) status += " · " + prayerReminder(item);
            }
            LinearLayout card = new LinearLayout(activity);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setMinimumHeight(activity.dp(64));
            card.setPaddingRelative(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(8));
            android.widget.ImageView icon = new android.widget.ImageView(activity);
            icon.setImageResource(type.equals("group") ? R.drawable.ic_widget_group
                    : type.equals("prayer") ? R.drawable.ic_widget_prayer : R.drawable.ic_widget_collection);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            card.addView(icon, new LinearLayout.LayoutParams(activity.dp(24), activity.dp(24)));
            LinearLayout labels = activity.pageItems();
            labels.setPaddingRelative(activity.dp(16), 0, 0, 0);
            TextView titleView = activity.pageText(item.optString("title"), 18, false);
            titleView.setGravity(Gravity.START);
            labels.addView(titleView);
            if (!status.equalsIgnoreCase(item.optString("title"))) {
                TextView statusView = activity.pageText(status, 14, true);
                statusView.setGravity(Gravity.START);
                labels.addView(statusView);
            }
            card.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            card.setOnClickListener(v -> {
                if (type.equals("group")) { parent = item.optString("id"); list(); }
                else if (type.equals("prayer")) { prayerWidget = item.optString("id"); prayerTimes(); }
                else read(item.optString("id"), 0);
            });
            items.addView(card);
            activity.addPageDivider(items);
        }
        permissionRows(items, collections.stream().anyMatch(item ->
                !"off".equals(item.optString("reminderMode", "schedule")) && !item.optBoolean("must") && !item.optBoolean("urgent")));
    }

    private void reorder() {
        page = REORDER;
        LinearLayout items = screen("Reorder widgets", "Back to Widgets", this::list, "Done", 0, this::list);
        List<JSONObject> widgets = WidgetStore.children(activity, parent, ReminderDelivery.all(activity));
        for (int i = 0; i < widgets.size(); i++) {
            int index = i;
            JSONObject widget = widgets.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(activity.dp(16), 0, activity.dp(8), 0);
            TextView title = activity.pageText(widget.optString("title"), 18, false);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            for (int direction : new int[]{-1, 1}) {
                int target = index + direction;
                if (target < 0 || target >= widgets.size()) continue;
                String label = direction < 0 ? "Up" : "Down";
                TextView button = activity.actionButton(label, activity.dp(16), v -> {
                    int y = scroll.getScrollY();
                    java.util.Collections.swap(widgets, index, target);
                    WidgetStore.saveOrder(activity, parent, widgets);
                    reorder();
                    restoreScroll(y);
                });
                button.setContentDescription("Move " + widget.optString("title") + " " + label.toLowerCase(Locale.ROOT));
                row.addView(button);
            }
            items.addView(row);
            activity.addPageDivider(items);
        }
    }

    private void leaveGroup() {
        if (parent.isEmpty()) { activity.showMain(); return; }
        JSONObject group = WidgetStore.node(activity, parent);
        parent = group == null ? "" : group.optString("parent");
        list();
    }

    private void addWidget() {
        choose("Add widget", new String[]{"Collection", "Prayer times", "Group"}, -1, selected -> {
            if (selected == 0) choose("Add collection", new String[]{"New collection", "Import local file"}, -1,
                    action -> { if (action == 0) edit(null); else importCollections(); });
            else editNode(WidgetStore.create(selected == 1 ? "prayer" : "group",
                    selected == 1 ? "Prayer times" : "", parent));
        });
    }

    private void chooseParent(JSONObject item, Runnable redraw) {
        List<String> ids = new ArrayList<>(), titles = new ArrayList<>();
        ids.add(""); titles.add("Widgets");
        JSONArray nodes = WidgetStore.nodes(activity);
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (node == null || !"group".equals(node.optString("type"))
                    || WidgetStore.descendant(nodes, node.optString("id"), item.optString("id"))) continue;
            ids.add(node.optString("id")); titles.add(node.optString("title"));
        }
        choose("Move to group", titles.toArray(new String[0]), ids.indexOf(item.optString("parent")), index -> {
            put(item, "parent", ids.get(index)); redraw.run();
        });
    }

    private String parentTitle(JSONObject item) {
        JSONObject group = WidgetStore.node(activity, item.optString("parent"));
        return group == null ? "Widgets" : group.optString("title");
    }

    private void editNode(JSONObject source) {
        nodeDraft = copy(source);
        nodeEditor();
    }

    private void nodeEditor() {
        page = NODE_EDIT;
        boolean group = "group".equals(nodeDraft.optString("type"));
        LinearLayout items = screen(group ? "Group settings" : "Prayer times settings", "Cancel editing",
                this::list, "Save", 0, () -> {
                    if (nodeDraft.optString("title").trim().isEmpty()) {
                        new AlertDialog.Builder(activity).setMessage("Enter a title.").setPositiveButton("OK", null).show();
                        return;
                    }
                    JSONObject savedNode = copy(nodeDraft);
                    activity.hideKeyboard();
                    updateWidget(() -> WidgetStore.save(activity, savedNode), this::list);
                });
        field(items, "Title", nodeDraft.optString("title"), false, value -> put(nodeDraft, "title", value));
        row(items, "Group", parentTitle(nodeDraft), () -> chooseParent(nodeDraft, this::nodeEditor));
        if (!group) activity.addPageSection(items, "Uses phone location and local time. Collection reminders use these same prayer times.");
        if (WidgetStore.node(activity, nodeDraft.optString("id")) != null) row(items, "Delete widget", "", () ->
                new AlertDialog.Builder(activity).setMessage(group
                        ? "Delete this group? Its widgets move to the parent page." : "Delete this prayer times widget?")
                        .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog, which) -> {
                            JSONObject deleted = nodeDraft;
                            updateWidget(() -> WidgetStore.delete(activity, deleted), () -> {
                                if (parent.equals(deleted.optString("id"))) parent = deleted.optString("parent");
                                list();
                            });
                        }).show());
    }

    private String prayerReminder(JSONObject item) {
        return item.optInt("offset", 5) + " min after "
                + ("fajr".equals(item.optString("reminderMode")) ? "Fajr" : "Maghrib");
    }

    private void permissionRows(LinearLayout items, boolean gentle) {
        boolean overlay = gentle && !Settings.canDrawOverlays(activity);
        boolean notifications = !activity.getSystemService(android.app.NotificationManager.class).areNotificationsEnabled();
        boolean exact = !ReminderDelivery.exact(activity);
        if (overlay || notifications || exact) activity.addPageSection(items, "Delivery settings");
        if (overlay) {
            row(items, "Allow floating pills", "", () -> openSetting(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
        }
        if (notifications) {
            row(items, "Allow notifications", "", () -> {
                if (Build.VERSION.SDK_INT >= 33
                        && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 3);
                } else if (Build.VERSION.SDK_INT >= 26) {
                    Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
                    activity.startActivity(intent);
                } else openSetting(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            });
        }
        if (exact) {
            row(items, "Allow exact timing", "May be delayed",
                    () -> openSetting(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
        }
    }

    private void openSetting(String action) {
        try {
            activity.startActivity(new Intent(action, Uri.fromParts("package", activity.getPackageName(), null)));
        } catch (android.content.ActivityNotFoundException ignored) { }
    }

    void resume() {
        if (busyScroll == scroll && busyScroll != null) return;
        int y = scroll == null ? 0 : scroll.getScrollY();
        if (page == LIST) list();
        else if (page == READ) read(reading, occurrence);
        else if (page == PRAYER_TIMES) prayerTimes();
        else return;
        restoreScroll(y);
    }

    void back() {
        activity.hideKeyboard();
        switch (page) {

            case PRAYER_TIMES: list(); break;
            case REPEAT:
            case TIMES:
            case EARLY: schedule(); break;
            case SCHEDULE: editor(); break;
            case EDIT:
                if (reading == null) list();
                else read(reading, occurrence);
                break;
            case READ: list(); break;
            case NODE_EDIT:
            case REORDER: list(); break;
            default: leaveGroup();
        }
    }

    boolean busy() { return busyScroll != null; }

    boolean onList() { return page == LIST && parent.isEmpty(); }

    boolean open(Intent intent) {
        if (intent == null || !ReminderDelivery.OPEN.equals(intent.getAction())) return false;
        if (intent.getComponent() == null || !(activity.getPackageName() + ".ReminderEntry")
                .equals(intent.getComponent().getClassName())) return false;
        Uri data = intent.getData();
        if (data == null || !"kld-reminder".equals(data.getScheme())) return false;
        String path = data.getSchemeSpecificPart();
        if (path == null || path.length() > 55 || path.indexOf('/') != 36) return false;
        String id = path.substring(0, 36);
        long due;
        try { due = Long.parseLong(path.substring(37)); }
        catch (NumberFormatException ignored) { return false; }
        JSONObject item = ReminderDelivery.get(activity, id);
        if (item == null || (due != 0 && !ReminderDelivery.canOpen(item, due))) return false;
        parent = item.optString("parent");
        read(id, due);
        return true;
    }

    private static String progress(int finished, int total) {
        return String.format(Locale.getDefault(), "%d of %d complete", finished, total);
    }

    void read(String id, long due) {
        JSONObject item = ReminderDelivery.get(activity, id);
        if (item == null) { list(); return; }
        page = READ;
        reading = id;
        boolean scheduled = "schedule".equals(item.optString("reminderMode", "schedule"));
        occurrence = !"off".equals(item.optString("reminderMode", "schedule"))
                ? (ReminderDelivery.canOpen(item, due) ? due : item.optLong("current")) : 0;
        boolean urgent = item.optBoolean("urgent") && item.optLong("pending") > 0;
        LinearLayout items = screen(item.optString("title"), urgent ? null : "Back to Widgets", urgent ? null : this::list,
                urgent ? null : "Edit", 0, urgent ? null : () -> edit(item));
        JSONArray texts = item.optJSONArray("entries");
        long displayedOccurrence = occurrence;
        JSONArray metadata = item.optJSONArray("details");
        JSONObject counts = CollectionProgress.counts(item, occurrence);
        int[] remainingCounts = new int[texts.length()];
        int finished = 0;
        for (int i = 0; i < texts.length(); i++) {
            remainingCounts[i] = CollectionProgress.remaining(metadata, counts, i);
            if (remainingCounts[i] == 0) finished++;
        }
        activity.addPageSection(items, progress(finished, texts.length()));
        boolean single = !urgent && scheduled && item.optBoolean("rotation") && due > 0;
        for (int i = 0; i < texts.length(); i++) {
            int remaining = remainingCounts[i];
            if (remaining == 0 || (single && i != item.optInt("lastIndex", -1))) continue;
            int index = i;
            String text = texts.optString(i);
            JSONObject detail = metadata == null ? null : metadata.optJSONObject(i);
            activity.addPageSection(items, "التكرار المتبقي: " + remaining);
            TextView entry = body(items, text);
            entry.setMinHeight(activity.dp(48));
            java.util.function.Consumer<Boolean> read = finish -> {
                int y = scroll.getScrollY();
                updateWidget(() -> ReminderDelivery.readEntry(activity, id, displayedOccurrence, index, finish), () -> {
                    if (urgent && activity.openUrgent()) { restoreScroll(y); return; }
                    if (urgent) activity.showMain();
                    else { read(id, due); restoreScroll(y); }
                });
            };
            entry.setOnClickListener(v -> read.accept(false));
            entry.setContentDescription(text + " · " + remaining + " remaining. Tap after each reading.");
            LinearLayout actions = new LinearLayout(activity);
            TextView once = activity.pageAction("Read once", R.drawable.ic_read_once, () -> read.accept(false));
            once.setContentDescription("Read once");
            actions.addView(once);
            TextView all = activity.pageAction("Finish", R.drawable.ic_read_all, () -> read.accept(true));
            all.setContentDescription("Finish repetitions");
            actions.addView(all);
            items.addView(actions);
            if (detail != null) {
                if (!detail.optString("description").isEmpty()) body(items, detail.optString("description"));
                JSONArray refs = detail.optJSONArray("sourceReference");
                if (refs != null && refs.length() > 0) body(items, "المصدر: " + TextUtils.join("، ", toStrings(refs)));
            }
            activity.addPageDivider(items);
        }
    }

    private void importCollections() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        activity.startActivityForResult(intent, 5);
    }

    void importCollections(Uri uri) {
        Context context = activity.getApplicationContext();
        String targetParent = parent;
        String failure = "Import failed. Choose valid collection JSON under 2 MB. Existing data was kept.";
        new Thread(() -> {
            JSONArray incoming;
            try {
                if (!"content".equals(uri.getScheme())) throw new java.io.IOException();
                try (java.io.InputStream input = context.getContentResolver().openInputStream(uri)) {
                    java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int size;
                    while ((size = input.read(buffer)) != -1) {
                        if (output.size() + size > 2_000_000) throw new java.io.IOException();
                        output.write(buffer, 0, size);
                    }
                    incoming = CollectionStore.validate(output.toString("UTF-8"));
                }
            } catch (Exception invalid) {
                showImportResult(failure, false);
                return;
            }
            ReminderDelivery.runInBackground(() -> {
                try {
                    JSONObject group = WidgetStore.node(context, targetParent);
                    WidgetStore.importCollections(context, incoming, group == null ? "" : targetParent, false);
                    showImportResult("Imported " + incoming.length() + " collection widgets", true);
                } catch (Exception invalid) {
                    showImportResult(failure, false);
                }
            });
        }, "collection-import").start();
    }

    private void showImportResult(String message, boolean imported) {
        activity.runOnUiThread(() -> {
            if (!activity.isShowingReminderScreen()) return;
            if (imported && page == LIST) resume();
            new AlertDialog.Builder(activity).setMessage(message).setPositiveButton("OK", null).show();
        });
    }

    private static List<String> toStrings(JSONArray values) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) result.add(values.optString(i));
        return result;
    }

    void locationPermissionResult(boolean granted) {
        if (granted) captureLocation();
        else if (page == PRAYER_TIMES) prayerTimes();
    }

    private void prayerTimes() {
        page = PRAYER_TIMES;
        JSONObject widget = WidgetStore.node(activity, prayerWidget);
        LinearLayout items = screen(widget == null ? "Prayer times" : widget.optString("title"), "Back to Widgets",
                this::list, "Edit", 0, () -> { if (widget != null) editNode(widget); });
        boolean allowed = activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED
                || activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        Location location = PrayerTimes.saved(activity);
        if (!allowed) {
            activity.addPageSection(items, "Use your phone location to calculate local prayer times.");
            row(items, "Use phone location", "", () -> activity.requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 4));
            return;
        }
        if (location == null) {
            activity.addPageSection(items, locationRequested ? "Finding phone location…" : "Location is not available yet.");
            row(items, "Get current location", "", this::captureLocation);
            row(items, "Open location settings", "", () -> {
                try { activity.startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)); }
                catch (android.content.ActivityNotFoundException ignored) { }
            });
            return;
        }
        int[] times = PrayerTimes.calculate(Calendar.getInstance(), location.getLatitude(), location.getLongitude(),
                TimeZone.getDefault());
        String[] names = {"الفجر", "الشروق", "الظهر", "العصر", "المغرب", "العشاء"};
        for (int i = 0; i < names.length; i++) row(items, names[i], timeOfDay(times[i]), null);
        activity.addPageSection(items, "Egyptian Survey · Phone local time\nReminders are set in each collection’s settings.");
        row(items, "Refresh phone location", "", this::captureLocation);
    }

    private String timeOfDay(int minute) {
        Calendar time = Calendar.getInstance();
        time.set(Calendar.HOUR_OF_DAY, minute / 60);
        time.set(Calendar.MINUTE, minute % 60);
        time.set(Calendar.SECOND, 0);
        return DateFormat.getTimeFormat(activity).format(time.getTime());
    }

    @SuppressWarnings("MissingPermission")
    private void captureLocation() {
        boolean allowed = activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED
                || activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (!allowed) { prayerTimes(); return; }
        LocationManager manager = activity.getSystemService(LocationManager.class);
        if (locationListener != null) manager.removeUpdates(locationListener);
        locationRequested = true;
        Location best = null;
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                Location candidate = manager.getLastKnownLocation(provider);
                if (candidate != null && (best == null || candidate.getTime() > best.getTime())) best = candidate;
            } catch (SecurityException ignored) { }
        }
        if (best != null) PrayerTimes.save(activity, best);
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location value) {
                manager.removeUpdates(this);
                locationListener = null;
                locationRequested = false;
                PrayerTimes.save(activity, value);
                if (page == PRAYER_TIMES) prayerTimes();
            }
            @Override public void onProviderDisabled(String provider) { }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onStatusChanged(String provider, int status, android.os.Bundle extras) { }
        };
        locationListener = listener;
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                if (manager.isProviderEnabled(provider)) manager.requestSingleUpdate(provider, listener, Looper.getMainLooper());
            } catch (SecurityException ignored) { }
        }
        if (best != null) prayerTimes();
        else {
            prayerTimes();
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (locationListener == listener) {
                    manager.removeUpdates(listener);
                    locationListener = null;
                    locationRequested = false;
                    if (page == PRAYER_TIMES) prayerTimes();
                }
            }, 20_000L);
        }
    }

    private void edit(JSONObject item) {
        if (item == null) {
            draft = ReminderDelivery.create();
            put(draft, "reminderMode", "off");
            put(draft, "parent", parent);
        }
        else {
            try { draft = new JSONObject(item.toString()); }
            catch (org.json.JSONException e) { throw new IllegalStateException(e); }
        }
        rule = ReminderDelivery.object(draft, "schedule");
        if (("fajr".equals(draft.optString("reminderMode")) || "maghrib".equals(draft.optString("reminderMode")))
                && !rule.optBoolean("prayerDates")) initPrayerDates();
        entries.clear();
        details.clear();
        JSONArray texts = draft.optJSONArray("entries");
        if (texts != null) for (int i = 0; i < texts.length(); i++) {
            entries.add(texts.optString(i));
            JSONArray metadata = draft.optJSONArray("details");
            JSONObject detail = metadata == null ? null : metadata.optJSONObject(i);
            details.add(detail == null ? new JSONObject() : detail);
        }
        if (entries.isEmpty()) { entries.add(""); details.add(new JSONObject()); }
        editor();
    }

    private void initPrayerDates() {
        put(rule, "start", ReminderSchedule.day(System.currentTimeMillis(), TimeZone.getDefault()));
        put(rule, "repeat", ReminderSchedule.DAILY);
        put(rule, "step", 1);
        for (String key : new String[]{"end", "stop", "count", "weekdays", "ordinal", "fromDone"}) rule.remove(key);
        put(rule, "prayerDates", true);
    }

    private void editor() {
        page = EDIT;
        boolean existing = ReminderDelivery.get(activity, draft.optString("id")) != null;
        LinearLayout items = screen(existing ? "Collection settings" : "New collection", "Cancel editing",
                this::back, "Save", 0, this::save);
        error = body(items, "");
        error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        field(items, "Title", draft.optString("title"), false, value -> put(draft, "title", value));
        row(items, "Group", parentTitle(draft), () -> chooseParent(draft, this::renderEditorAtScroll));
        String mode = draft.optString("reminderMode", "schedule");
        row(items, "Reminder", mode.equals("off") ? "Off" : "On", () -> {
            if (mode.equals("off")) put(draft, "reminderMode", draft.optString("savedReminderMode", "schedule"));
            else { put(draft, "savedReminderMode", mode); put(draft, "reminderMode", "off"); }
            renderEditorAtScroll();
        });
        if (!mode.equals("off")) {
            String summary = mode.equals("schedule")
                    ? (rule.optInt("repeat") == ReminderSchedule.ONCE
                        ? dateText(rule.optInt("start")) : repeatSummary(rule))
                    : prayerReminder(draft);
            row(items, "Schedule", summary, this::schedule);
        }
        if (mode.equals("schedule")) {
            boolean rotation = draft.optBoolean("rotation");
            row(items, "Show", rotation ? "One entry at a time" : "All entries", () ->
                    choose("Show", new String[]{"All entries", "One entry at a time"}, rotation ? 1 : 0, index -> {
                        put(draft, "rotation", index == 1);
                        if (index == 1) rule.remove("fromDone");
                        renderEditorAtScroll();
                    }));
            if (rotation) {
                row(items, "Entry order", draft.optBoolean("shuffle") ? "Random" : "In order", () ->
                        choose("Entry order", new String[]{"In order", "Random"}, draft.optBoolean("shuffle") ? 1 : 0,
                                index -> { put(draft, "shuffle", index == 1); renderEditorAtScroll(); }));
            }
        }
        if (!mode.equals("off")) {
            int priority = draft.optBoolean("urgent") ? 2 : draft.optBoolean("must") ? 1 : 0;
            row(items, "Priority", new String[]{"Gentle", "Must-Read", "Urgent"}[priority], () ->
                    choose("Priority", new String[]{"Gentle", "Must-Read", "Urgent"}, priority,
                            index -> { put(draft, "must", index == 1); put(draft, "urgent", index == 2); renderEditorAtScroll(); }));
        }
        row(items, "Stop after completing today", draft.optBoolean("stopForDay", true) ? "On" : "Off", () -> {
            put(draft, "stopForDay", !draft.optBoolean("stopForDay", true));
            renderEditorAtScroll();
        });
        activity.addPageSection(items, "Entries");
        for (int i = 0; i < entries.size(); i++) {
            final int index = i;
            field(items, "Entry " + (i + 1), entries.get(i), true, value -> entries.set(index, value));
            JSONObject detail = details.get(i);
            row(items, "Repeat count", Integer.toString(detail.optInt("repeatCount", 1)), () ->
                    number("Repeat count", detail.optInt("repeatCount", 1), Integer.MAX_VALUE, value -> {
                        put(detail, "repeatCount", value); renderEditorAtScroll();
                    }));
            field(items, "Description", detail.optString("description"), true, value -> put(detail, "description", value));
            JSONArray refs = detail.optJSONArray("sourceReference");
            field(items, "Sources (one per line)", refs == null ? "" : TextUtils.join("\n", toStrings(refs)), true, value -> {
                JSONArray sources = new JSONArray();
                for (String line : value.split("\n")) if (!line.trim().isEmpty()) sources.put(line.trim());
                put(detail, "sourceReference", sources);
            });
            if (entries.size() > 1) row(items, "Manage entry " + (i + 1), "", () -> manageEntry(index));
        }
        TextView addEntry = activity.pageAction("Add entry", R.drawable.ic_page_add, () -> {
            entries.add("");
            details.add(new JSONObject());
            editor();
            EditText entry = lastField;
            entry.post(() -> entry.requestFocus());
        });
        addEntry.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        items.addView(addEntry);
        activity.addPageDivider(items);
        if (existing) row(items, "Delete widget", "", () ->
                new AlertDialog.Builder(activity).setMessage("Delete " + draft.optString("title") + "?")
                        .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog, which) -> {
                            String id = draft.optString("id");
                            updateWidget(() -> ReminderDelivery.delete(activity, id), this::list);
                        }).show());
    }

    private void manageEntry(int index) {
        List<String> options = new ArrayList<>();
        if (index > 0) options.add("Move earlier");
        if (index < entries.size() - 1) options.add("Move later");
        options.add("Remove");
        choose("Entry " + (index + 1), options.toArray(new String[0]), -1, selected -> {
            String action = options.get(selected);
            if (action.equals("Remove")) { entries.remove(index); details.remove(index); }
            else {
                int other = index + (action.equals("Move earlier") ? -1 : 1);
                java.util.Collections.swap(entries, index, other);
                java.util.Collections.swap(details, index, other);
            }
            renderEditorAtScroll();
        });
    }

    private void renderEditorAtScroll() {
        int y = scroll.getScrollY();
        editor();
        restoreScroll(y);
    }

    private void restoreScroll(int y) {
        ScrollView view = scroll;
        view.post(() -> view.scrollTo(0, y));
    }

    private void save() {
        String title = draft.optString("title").trim();
        JSONArray texts = new JSONArray();
        JSONArray metadata = new JSONArray();
        for (int i = 0; i < entries.size(); i++) {
            String text = entries.get(i).trim();
            if (text.isEmpty()) continue;
            texts.put(text);
            JSONObject detail = details.get(i);
            put(detail, "arabic", text);
            if (!detail.has("repeatCount")) put(detail, "repeatCount", 1);
            if (!detail.has("sourceReference")) put(detail, "sourceReference", new JSONArray());
            metadata.put(detail);
        }
        put(draft, "details", metadata);
        int start = rule.optInt("start");
        int repeat = rule.optInt("repeat");
        int from = ReminderSchedule.startMinute(rule), until = rule.optInt("until", -1);
        int width = until < 0 ? 1440 - from : Math.floorMod(until - from, 1440);
        String problem = null;
        if (title.isEmpty() || texts.length() == 0) problem = "Enter a title and at least one entry.";
        if (problem == null && !"off".equals(draft.optString("reminderMode", "schedule"))) {
            if (rule.optInt("end", start) < start) problem = "Choose an end date on or after the start date.";
            else if (rule.optInt("stop", start) < start) problem = "Choose a repeat end date on or after the start date.";
            else if (!"schedule".equals(draft.optString("reminderMode", "schedule")) && repeat >= ReminderSchedule.INTERVAL && until < 0) problem = "Choose when the prayer reminder window ends.";
            else if ("schedule".equals(draft.optString("reminderMode", "schedule")) && width == 0) problem = "Choose different start and end times.";
            else if ("schedule".equals(draft.optString("reminderMode", "schedule")) && repeat == ReminderSchedule.RANDOM && rule.optInt("step", 1) > width) {
                problem = "Choose no more appearances than minutes in the window.";
            } else if ("schedule".equals(draft.optString("reminderMode", "schedule")) && repeat < ReminderSchedule.INTERVAL && until >= 0 && !rule.optBoolean("fromDone")) {
                JSONArray times = rule.optJSONArray("times");
                if (times != null) for (int i = 0; i < times.length(); i++) {
                    if (Math.floorMod(times.optInt(i) - from, 1440) >= width) {
                        problem = "Keep additional times within the window.";
                    }
                }
            }
        }
        if (problem != null) {
            error.setText(problem);
            error.setVisibility(View.VISIBLE);
            activity.hideKeyboard();
            scroll.scrollTo(0, 0);
            return;
        }
        put(draft, "title", title);
        put(draft, "entries", texts);
        activity.hideKeyboard();
        JSONObject savedDraft = copy(draft);
        updateWidget(() -> ReminderDelivery.save(activity, savedDraft), this::list);
    }

    private static JSONObject copy(JSONObject source) {
        try { return new JSONObject(source.toString()); }
        catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }

    private void updateWidget(Runnable work, Runnable render) {
        ScrollView current = scroll;
        if (busyScroll == current) return;
        busyScroll = current;
        ReminderDelivery.runInBackground(() -> {
            work.run();
            activity.runOnUiThread(() -> {
                if (busyScroll == current) busyScroll = null;
                if (scroll == current && activity.isShowingReminderScreen()) render.run();
            });
        });
    }

    private void schedule() {
        page = SCHEDULE;
        LinearLayout items = screen("Schedule", "Back to collection", this::editor, "Done", 0, this::editor);
        String mode = draft.optString("reminderMode", "schedule");
        String[] modes = {"schedule", "fajr", "maghrib"};
        int selected = Arrays.asList(modes).indexOf(mode);
        row(items, "Time", mode.equals("schedule") ? timeText(ReminderSchedule.startMinute(rule)) : prayerReminder(draft), () ->
                choose("Time", new String[]{"Choose time", "After Fajr", "After Maghrib"}, selected, index -> {
                    if (index == 0) pickTime(ReminderSchedule.startMinute(rule), time -> {
                        put(draft, "reminderMode", "schedule"); put(rule, "time", time); schedule();
                    });
                    else {
                        put(draft, "reminderMode", modes[index]);
                        if (!rule.optBoolean("prayerDates")) initPrayerDates();
                        rule.remove("fromDone");
                        schedule();
                    }
                }));
        if (!mode.equals("schedule")) {
            row(items, "Minutes after prayer", Integer.toString(draft.optInt("offset", 5)), () ->
                    choose("Minutes after prayer", new String[]{"0", "5", "10", "15", "30"}, -1, index -> {
                        put(draft, "offset", new int[]{0, 5, 10, 15, 30}[index]); schedule();
                    }));
            activity.addPageSection(items, "Phone location and local time");
            row(items, "Prayer times and location", "", () ->
                    new AlertDialog.Builder(activity).setMessage("Save the collection, then open a Prayer times widget to set or refresh phone location.")
                            .setPositiveButton("OK", null).show());
        }
        int today = ReminderSchedule.day(System.currentTimeMillis(), mode.equals("schedule") ? new ReminderSchedule(rule).zone : TimeZone.getDefault());
        quickDates(items, "Today", () -> setDate(today), "Tomorrow", () -> setDate(today + 1));
        if (mode.equals("schedule")) quickDates(items, "Next week", () -> setDate(today + 7), "Tonight", () -> {
            ReminderSchedule schedule = new ReminderSchedule(rule);
            int localToday = ReminderSchedule.day(System.currentTimeMillis(), schedule.zone);
            if (schedule.time(localToday, 1200) <= System.currentTimeMillis()) localToday++;
            put(rule, "time", 1200);
            setDate(localToday);
        });
        int start = rule.optInt("start");
        row(items, "Start date", dateText(start), () -> pickDate(start, this::setDate));
        optionalDate(items, "End date", "end", "No date limit", this::schedule);
        if (!mode.equals("schedule")) {
            if (rule.optInt("repeat") >= ReminderSchedule.INTERVAL) {
                int until = rule.optInt("until", -1);
                row(items, "Window ends", until < 0 ? "Required" : timeText(until), () ->
                        pickTime(until < 0 ? 720 : until, time -> { put(rule, "until", time); schedule(); }));
            }
            row(items, "Repeat", repeatSummary(rule), this::repeat);
            return;
        }
        int minute = ReminderSchedule.startMinute(rule);
        if (rule.has("time")) row(items, "Clear time", "", () -> { rule.remove("time"); schedule(); });
        int until = rule.optInt("until", -1);
        row(items, "Window ends", until < 0 ? "No window" : timeText(until), () ->
                pickTime(until < 0 ? (minute + 60) % 1440 : until,
                        time -> { put(rule, "until", time); schedule(); }));
        if (until >= 0) row(items, "Clear window", "", () -> { rule.remove("until"); schedule(); });
        if (rule.optInt("repeat") < ReminderSchedule.INTERVAL && !rule.optBoolean("fromDone")) {
            JSONArray times = rule.optJSONArray("times");
            row(items, "Additional times", times == null ? "None" : Integer.toString(times.length()), this::times);
        }
        row(items, "Time zone", rule.optString("zone", "Phone local time").replace('_', ' '), this::zones);
        row(items, "Repeat", repeatSummary(rule), this::repeat);
        if (rule.optInt("repeat") < ReminderSchedule.INTERVAL) {
            JSONArray offsets = rule.optJSONArray("early");
            row(items, "Early alerts", offsets == null ? "None" : offsets.length() + " set", this::early);
        }
    }

    private void quickDates(LinearLayout items, String first, Runnable selectFirst, String second, Runnable selectSecond) {
        LinearLayout pair = new LinearLayout(activity);
        pair.addView(activity.pageAction(first, 0, selectFirst), new LinearLayout.LayoutParams(0, -2, 1));
        pair.addView(activity.pageAction(second, 0, selectSecond), new LinearLayout.LayoutParams(0, -2, 1));
        items.addView(pair);
        activity.addPageDivider(items);
    }

    private void times() {
        page = TIMES;
        LinearLayout items = scheduleSubpage("Additional times");
        JSONArray values = rule.optJSONArray("times");
        int count = values == null ? 0 : values.length();
        for (int i = 0; i < count; i++) {
            int minute = values.optInt(i);
            row(items, timeText(minute), "Remove", () -> changeTime(minute, false));
        }
        if (count < 24) row(items, "Add time", "", () ->
                pickTime((ReminderSchedule.startMinute(rule) + 60) % 1440, value -> changeTime(value, true)));
    }

    private void changeTime(int minute, boolean add) {
        JSONArray old = rule.optJSONArray("times"), updated = new JSONArray();
        if (old != null) for (int i = 0; i < old.length(); i++) {
            if (old.optInt(i) != minute) updated.put(old.optInt(i));
        }
        if (add && minute != ReminderSchedule.startMinute(rule)) updated.put(minute);
        if (updated.length() == 0) rule.remove("times");
        else put(rule, "times", updated);
        times();
    }

    private void setDate(int day) {
        put(rule, "start", day);
        schedule();
    }

    private void optionalDate(LinearLayout items, String label, String key, String empty, Runnable redraw) {
        int day = rule.optInt(key, rule.optInt("start"));
        row(items, label, rule.has(key) ? dateText(day) : empty,
                () -> pickDate(day, result -> { put(rule, key, result); redraw.run(); }));
        if (rule.has(key)) row(items, "Clear " + label.toLowerCase(Locale.ROOT), "", () -> {
            rule.remove(key);
            redraw.run();
        });
    }

    private String scheduleSummary(JSONObject schedule) {
        if (schedule == null) return "";
        int repeat = schedule.optInt("repeat");
        int until = schedule.optInt("until", -1);
        String timing = repeat == ReminderSchedule.ONCE ? dateText(schedule.optInt("start")) : repeatSummary(schedule);
        if (repeat < ReminderSchedule.INTERVAL || until >= 0) {
            timing += " · " + timeText(ReminderSchedule.startMinute(schedule));
            if (until >= 0) timing += "–" + timeText(until);
        }
        return timing;
    }

    private String repeatSummary(JSONObject schedule) {
        int repeat = schedule.optInt("repeat");
        int step = schedule.optInt("step", 1);
        String count = NumberFormat.getIntegerInstance().format(step);
        if (repeat == ReminderSchedule.INTERVAL) return "Every " + count + " min";
        if (repeat == ReminderSchedule.RANDOM) return count + " random " + (step == 1 ? "time" : "times") + " per day";
        if (step > 1 && repeat != ReminderSchedule.ONCE) {
            return "Every " + count + " " + CALENDAR_UNITS[repeat];
        }
        return ReminderSchedule.REPEATS[repeat];
    }

    private static final String[] CALENDAR_UNITS = {"", "days", "weeks", "months", "years"};

    private void repeat() {
        page = REPEAT;
        LinearLayout items = scheduleSubpage("Repeat");
        int repeat = rule.optInt("repeat");
        String[] frequencies = ReminderSchedule.REPEATS;
        row(items, "Frequency", ReminderSchedule.REPEATS[repeat], () ->
                choose("Frequency", frequencies, repeat, index -> {
                    put(rule, "repeat", index);
                    if (repeat != index) {
                        put(rule, "step", index == ReminderSchedule.INTERVAL ? 30 : 1);
                        rule.remove("weekdays");
                        rule.remove("ordinal");
                        rule.remove("fromDone");
                        rule.remove("count");
                        rule.remove("stop");
                    }
                    repeat();
                }));
        if (repeat == ReminderSchedule.ONCE) return;
        String label = repeat == ReminderSchedule.RANDOM ? "Times per day" : "Repeat every";
        String[] units = {"", "days", "weeks", "months", "years", "minutes", "times"};
        int step = rule.optInt("step", 1);
        row(items, label, step + " " + units[repeat], () ->
                number(label, step, repeat >= ReminderSchedule.INTERVAL ? 1440 : 100, result -> {
                    put(rule, "step", result); repeat();
                }));
        if (repeat == ReminderSchedule.WEEKLY) {
            row(items, "Days of the week", weekdaySummary(), this::weekdays);
        } else if (repeat == ReminderSchedule.MONTHLY) {
            row(items, "Monthly pattern", rule.optBoolean("ordinal") ? "Weekday of month" : "Day of month",
                    () -> choose("Monthly pattern", new String[]{"Day of month", "Weekday of month"},
                            rule.optBoolean("ordinal") ? 1 : 0,
                            index -> { put(rule, "ordinal", index == 1); repeat(); }));
        }
        if ("schedule".equals(draft.optString("reminderMode")) && !draft.optBoolean("rotation") && repeat < ReminderSchedule.INTERVAL) {
            row(items, "Repeat from", rule.optBoolean("fromDone") ? "Completion" : "Scheduled date", () ->
                    choose("Repeat from", new String[]{"Scheduled date", "Completion"},
                            rule.optBoolean("fromDone") ? 1 : 0,
                            index -> { put(rule, "fromDone", index == 1); repeat(); }));
        }
        String end = rule.has("stop") ? dateText(rule.optInt("stop"))
                : rule.has("count") ? "After " + rule.optInt("count") + " times" : "Never";
        row(items, "Ends", end, () -> choose("Ends", new String[]{"Never", "On date", "After number of times"},
                rule.has("stop") ? 1 : rule.has("count") ? 2 : 0, index -> {
                    if (index == 1) pickDate(rule.optInt("stop", rule.optInt("start")), result -> {
                        rule.remove("count"); put(rule, "stop", result); repeat();
                    });
                    else if (index == 2) number("Number of times", rule.optInt("count", 10), 10000, result -> {
                        rule.remove("stop"); put(rule, "count", result); repeat();
                    });
                    else { rule.remove("stop"); rule.remove("count"); repeat(); }
                }));
    }

    private int weekdayMask() {
        int anchor = ReminderSchedule.date(rule.optInt("start")).get(Calendar.DAY_OF_WEEK) - 1;
        return rule.optInt("weekdays", 1 << anchor);
    }

    private String weekdaySummary() {
        String[] days = new java.text.DateFormatSymbols().getShortWeekdays();
        List<String> values = new ArrayList<>();
        int mask = weekdayMask();
        for (int i = 0; i < 7; i++) if ((mask & (1 << i)) != 0) values.add(days[i + 1]);
        return android.text.TextUtils.join(", ", values);
    }

    private void weekdays() {
        String[] names = Arrays.copyOfRange(new java.text.DateFormatSymbols().getWeekdays(), 1, 8);
        boolean[] checked = new boolean[7];
        for (int i = 0; i < 7; i++) checked[i] = (weekdayMask() & (1 << i)) != 0;
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Days of the week")
                .setMultiChoiceItems(names, checked, (d, index, value) -> checked[index] = value)
                .setNegativeButton("Cancel", null).setPositiveButton("OK", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int mask = 0;
            for (int i = 0; i < 7; i++) if (checked[i]) mask |= 1 << i;
            if (mask == 0) return;
            put(rule, "weekdays", mask);
            dialog.dismiss();
            repeat();
        }));
        dialog.show();
    }

    private void early() {
        page = EARLY;
        LinearLayout items = scheduleSubpage("Early alerts");
        int[] presets = rule.has("time")
                ? new int[]{5, 15, 30, 60, 1440, 2880, 4320, 10080}
                : new int[]{1440, 2880, 4320, 10080};
        List<Integer> available = new ArrayList<>();
        for (int preset : presets) available.add(preset);
        JSONArray offsets = rule.optJSONArray("early");
        if (offsets != null) for (int i = 0; i < offsets.length(); i++) {
            int minutes = offsets.optInt(i);
            if (!available.contains(minutes)) available.add(minutes);
        }
        for (int minutes : available) {
            boolean enabled = hasOffset(minutes);
            row(items, offsetText(minutes), enabled ? "On" : "Off", () -> setOffset(minutes, !enabled));
        }
        row(items, "Custom early alert", "", () ->
                number("Minutes before", 15, 525600, minutes -> setOffset(minutes, true)));
    }

    private static String offsetText(int minutes) {
        if (minutes % 1440 == 0) {
            int days = minutes / 1440;
            return days == 1 ? "1 day early" : days + " days early";
        }
        return minutes + " min early";
    }

    private boolean hasOffset(int minutes) {
        JSONArray offsets = rule.optJSONArray("early");
        if (offsets != null) for (int i = 0; i < offsets.length(); i++) {
            if (offsets.optInt(i) == minutes) return true;
        }
        return false;
    }

    private void setOffset(int minutes, boolean enabled) {
        JSONArray old = rule.optJSONArray("early"), updated = new JSONArray();
        if (old != null) for (int i = 0; i < old.length(); i++) {
            if (old.optInt(i) != minutes) updated.put(old.optInt(i));
        }
        if (enabled) updated.put(minutes);
        if (updated.length() == 0) rule.remove("early");
        else put(rule, "early", updated);
        early();
    }

    private void zones() {
        String[] zones = TimeZone.getAvailableIDs();
        Arrays.sort(zones);
        String[] labels = new String[zones.length + 1];
        labels[0] = "Phone local time";
        for (int i = 0; i < zones.length; i++) labels[i + 1] = zones[i].replace('_', ' ');
        int selected = Arrays.binarySearch(zones, rule.optString("zone"));
        choose("Time zone", labels, Math.max(0, selected + 1), index -> {
            if (index == 0) rule.remove("zone");
            else put(rule, "zone", zones[index - 1]);
            schedule();
        });
    }

    private void pickDate(int day, IntConsumer onPick) {
        Calendar date = ReminderSchedule.date(day);
        DatePickerDialog dialog = new DatePickerDialog(activity, (picker, year, month, number) -> {
            Calendar selected = ReminderSchedule.date(0);
            selected.set(year, month, number, 0, 0, 0);
            onPick.accept(ReminderSchedule.day(selected.getTimeInMillis(), selected.getTimeZone()));
        }, date.get(Calendar.YEAR), date.get(Calendar.MONTH), date.get(Calendar.DAY_OF_MONTH));
        dialog.show();
    }

    private void pickTime(int minute, IntConsumer onPick) {
        new TimePickerDialog(activity, (picker, hour, minutes) -> {
            picker.clearFocus();
            onPick.accept(picker.getHour() * 60 + picker.getMinute());
        },
                minute / 60, minute % 60, DateFormat.is24HourFormat(activity)).show();
    }

    private static String dateText(int day) {
        java.text.DateFormat format = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM);
        Calendar date = ReminderSchedule.date(day);
        format.setTimeZone(date.getTimeZone());
        return format.format(date.getTime());
    }

    private String timeText(int minute) {
        SimpleDateFormat format = new SimpleDateFormat(DateFormat.is24HourFormat(activity) ? "HH:mm" : "h:mm a",
                Locale.getDefault());
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(minute * ReminderSchedule.MINUTE);
    }

    private void choose(String title, String[] options, int current, IntConsumer onPick) {
        activity.hideKeyboard();
        new AlertDialog.Builder(activity).setTitle(title)
                .setSingleChoiceItems(options, current, (dialog, index) -> {
                    dialog.dismiss(); onPick.accept(index);
                }).setNegativeButton("Cancel", null).show();
    }

    private void number(String title, int current, int max, IntConsumer onPick) {
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.format(Locale.getDefault(), "%d", current));
        input.setSelectAllOnFocus(true);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title).setView(input)
                .setNegativeButton("Cancel", null).setPositiveButton("OK", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int value;
            try { value = Integer.parseInt(input.getText().toString()); }
            catch (NumberFormatException e) { value = 0; }
            if (value < 1 || value > max) {
                input.setError("Enter a value from 1 to " + max);
                return;
            }
            dialog.dismiss();
            onPick.accept(value);
        }));
        dialog.show();
    }

    private LinearLayout scheduleSubpage(String title) {
        return screen(title, "Back to Schedule", this::schedule, "Done", 0, this::schedule);
    }

    private LinearLayout screen(String title, String backLabel, Runnable back,
                                String actionLabel, int actionIcon, Runnable action) {
        LinearLayout root = activity.column();
        activity.addPageHeader(root, title, backLabel, back, actionLabel, actionIcon, action);
        LinearLayout items = activity.pageItems();
        items.setFocusableInTouchMode(true);
        items.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        activity.addScrolled(root, items);
        scroll = (ScrollView) items.getParent();
        activity.showReminderScreen(root);
        return items;
    }

    private void row(LinearLayout items, String label, String value, Runnable action) {
        activity.addRow(items, label, value, action == null ? null : v -> action.run());
    }

    private TextView body(LinearLayout items, String text) {
        TextView view = activity.pageText(text, 18, false);
        int padding = activity.dp(16);
        view.setPadding(padding, activity.dp(8), padding, activity.dp(8));
        items.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }

    private void field(LinearLayout items, String name, String value, boolean multiple, Consumer<String> onChange) {
        EditText view = new EditText(activity);
        view.setId(View.generateViewId());
        TextView label = activity.pageText(name, 14, true);
        label.setLabelFor(view.getId());
        label.setPaddingRelative(activity.dp(16), activity.dp(12), activity.dp(16), 0);
        items.addView(label);
        view.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | (multiple ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        view.setMinHeight(activity.dp(48));
        view.setTextColor(MainActivity.TEXT);
        view.setTextSize(18);
        GradientDrawable background = new GradientDrawable();
        background.setColor(MainActivity.DIV);
        view.setBackground(background);
        view.setPaddingRelative(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10));
        view.setOnFocusChangeListener((v, focused) ->
                background.setStroke(activity.dp(1), focused ? MainActivity.SEC : MainActivity.DIV));
        if (Build.VERSION.SDK_INT >= 29 && view.getTextCursorDrawable() != null) {
            view.getTextCursorDrawable().mutate().setTint(MainActivity.TEXT);
        }
        view.setText(value);
        view.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                onChange.accept(s.toString());
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        LinearLayout.LayoutParams inset = new LinearLayout.LayoutParams(-1, -2);
        inset.setMarginStart(activity.dp(16));
        inset.setMarginEnd(activity.dp(16));
        inset.topMargin = activity.dp(4);
        items.addView(view, inset);
        lastField = view;
    }

    private static void put(JSONObject object, String key, Object value) {
        ReminderDelivery.put(object, key, value);
    }
}
