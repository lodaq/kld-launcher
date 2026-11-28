package app.kld.launcher;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class ReminderDelivery extends BroadcastReceiver {
    static final String OPEN = "app.kld.launcher.OPEN_REMINDER";
    private static final String ALARM = "app.kld.launcher.REMINDER_ALARM";
    private static final String GENTLE = "reminders_gentle", MUST_READ = "reminders_must_read";
    private static final ArrayDeque<Delivery> pills = new ArrayDeque<>();
    // The overlay outlives the receiver and uses only the application context.
    @SuppressLint("StaticFieldLeak") private static TextView pill;
    @SuppressLint("StaticFieldLeak") private static Delivery showing;
    // The worker serializes reminder writes and owns the separate pill window.
    private static final Handler handler = startWorker();

    private static Handler startWorker() {
        HandlerThread thread = new HandlerThread("reminder-delivery");
        thread.start();
        return new Handler(thread.getLooper());
    }

    static void runInBackground(Runnable work) {
        handler.post(work);
    }

    static void finishInBackground(PendingResult result, Runnable work) {
        runInBackground(() -> {
            try { work.run(); }
            finally { result.finish(); }
        });
    }
    private static final Runnable close = ReminderDelivery::closePill;

    static SharedPreferences store(Context context) {
        return context.getSharedPreferences("reminders", Context.MODE_PRIVATE);
    }

    static JSONObject object(JSONObject parent, String key) {
        JSONObject child = parent.optJSONObject(key);
        if (child == null) {
            child = new JSONObject();
            put(parent, key, child);
        }
        return child;
    }

    static void put(JSONObject object, String key, Object value) {
        try { object.put(key, value); } catch (JSONException e) { throw new IllegalArgumentException(key, e); }
    }

    static List<JSONObject> all(Context context) {
        List<JSONObject> items = new ArrayList<>();
        for (Object value : store(context).getAll().values()) {
            if (!(value instanceof String)) continue;
            try { items.add(new JSONObject((String) value)); } catch (JSONException ignored) { }
        }
        items.sort(Comparator.comparingLong(item -> item.optLong("created")));
        return items;
    }

    static JSONObject get(Context context, String id) {
        if (id == null || id.length() != 36) return null;
        String raw = store(context).getString(id, null);
        if (raw == null) return null;
        try { return new JSONObject(raw); } catch (JSONException ignored) { return null; }
    }

    private static void persist(Context context, JSONObject item) {
        store(context).edit().putString(item.optString("id"), item.toString()).apply();
    }

    static JSONObject create() {
        JSONObject item = new JSONObject();
        long now = System.currentTimeMillis();
        put(item, "id", UUID.randomUUID().toString());
        put(item, "created", now);
        put(object(item, "schedule"), "start", ReminderSchedule.day(now, java.util.TimeZone.getDefault()));
        return item;
    }

    static void save(Context context, JSONObject draft) {
        String id = draft.optString("id");
        JSONObject item = get(context, id);
        if (item == null) item = draft;
        boolean timingChanged = !item.optString("reminderMode", "schedule").equals(draft.optString("reminderMode", "schedule"))
                || !object(item, "schedule").toString().equals(object(draft, "schedule").toString())
                || item.optBoolean("rotation") != draft.optBoolean("rotation")
                || item.optInt("offset", 5) != draft.optInt("offset", 5);
        if (timingChanged || !item.has("since")) {
            put(item, "schedule", object(draft, "schedule"));
            put(item, "since", System.currentTimeMillis() - 1);
            if (timingChanged) {
                item.remove("completed");
                item.remove("completionCount");
                item.remove("completionDue");
            }
        }
        boolean modeChanged = item.optBoolean("rotation") != draft.optBoolean("rotation");
        boolean priorityChanged = item.optBoolean("must") != draft.optBoolean("must")
                || item.optBoolean("urgent") != draft.optBoolean("urgent");
        if (modeChanged) {
            item.remove("progress");
            item.remove("current");
            item.remove("pending");
        }
        if (timingChanged || priorityChanged) item.remove("pending");
        JSONArray entries = draft.optJSONArray("entries");
        if (!String.valueOf(item.optJSONArray("entries")).equals(String.valueOf(entries))
                || item.optBoolean("shuffle") != draft.optBoolean("shuffle")) {
            item.remove("order");
            item.remove("cursor");
            int pending = indexOf(entries, item.optString("lastEntry"));
            if (pending < 0) {
                cancelNotification(context, id, item.optLong("pending"));
                item.remove("pending");
                item.remove("lastEntry");
                item.remove("lastIndex");
            } else put(item, "lastIndex", pending);
            pruneEditedProgress(item, entries);
            item.remove("readCounts");
            item.remove("readKey");
        }
        for (String key : new String[]{"title", "entries", "rotation", "shuffle", "must", "urgent", "reminderMode", "savedReminderMode", "offset", "parent", "details", "stopForDay"}) {
            put(item, key, draft.opt(key));
        }
        if (timingChanged || priorityChanged) { cancelAlerts(context, id); PrayerTimes.cancelNotification(context, id); }
        persist(context, item);
        refresh(context, false);
        PrayerTimes.schedule(context);
    }

    static void delete(Context context, String id) {
        store(context).edit().remove(id).apply();
        PrayerTimes.cancelNotification(context, id);
        cancelAlerts(context, id);
        refresh(context, false);
        PrayerTimes.schedule(context);
    }

    private static int indexOf(JSONArray entries, String text) {
        if (entries != null) for (int i = 0; i < entries.length(); i++) {
            if (text.equals(entries.optString(i))) return i;
        }
        return -1;
    }

    private static void pruneEditedProgress(JSONObject item, JSONArray entries) {
        JSONObject progress = object(item, "progress");
        progress.keys().forEachRemaining(key -> {
            JSONArray old = progress.optJSONArray(key);
            JSONArray keep = new JSONArray();
            if (old != null) for (int i = 0; i < old.length(); i++) {
                String entry = old.optString(i);
                if (copies(keep, entry) < copies(entries, entry)) keep.put(entry);
            }
            put(progress, key, keep);
        });
    }

    private static int copies(JSONArray entries, String text) {
        int count = 0;
        for (int i = 0; i < entries.length(); i++) if (text.equals(entries.optString(i))) count++;
        return count;
    }

    static boolean done(JSONObject item, long occurrence, String text, int duplicate) {
        JSONArray checked = object(item, "progress").optJSONArray(String.valueOf(occurrence));
        if (checked != null) for (int i = 0; i < checked.length(); i++) {
            if (text.equals(checked.optString(i)) && duplicate-- == 0) return true;
        }
        return false;
    }

    private static boolean complete(JSONObject item, long occurrence) {
        JSONArray entries = item.optJSONArray("entries");
        JSONArray checked = object(item, "progress").optJSONArray(String.valueOf(occurrence));
        return entries != null && checked != null && entries.length() == checked.length();
    }

    static void finishEntry(Context context, String id, long occurrence, String text) {
        JSONObject item = get(context, id);
        if (item == null || item.optBoolean("rotation") || !canOpen(item, occurrence)
                || indexOf(item.optJSONArray("entries"), text) < 0 || complete(item, occurrence)) return;
        JSONObject progress = object(item, "progress");
        String key = String.valueOf(occurrence);
        JSONArray checked = progress.optJSONArray(key);
        if (checked == null) checked = new JSONArray();
        if (copies(checked, text) >= copies(item.optJSONArray("entries"), text)) return;
        checked.put(text);
        put(progress, key, checked);
        if (complete(item, occurrence)) {
            cancelNotification(context, id, occurrence);
            if (object(item, "schedule").optBoolean("fromDone")
                    && occurrence != item.optLong("completionDue")) {
                put(item, "completed", System.currentTimeMillis());
                put(item, "completionDue", occurrence);
                put(item, "completionCount", item.optInt("completionCount") + 1);
            }
        }
        persist(context, item);
        refresh(context, false);
    }

    static void readEntry(Context context, String id, long occurrence, int index, boolean finish) {
        JSONObject item = get(context, id);
        if (item == null || (occurrence != 0 && !canOpen(item, occurrence))) return;
        JSONArray entries = item.optJSONArray("entries");
        if (entries == null || index < 0 || index >= entries.length() || CollectionProgress.remaining(item, index, occurrence) == 0) return;
        CollectionProgress.read(item, index, occurrence, finish);
        if (item.optBoolean("rotation") && !item.optBoolean("urgent")) item.remove("pending");
        if (CollectionProgress.allRead(item, occurrence)) {
            if (item.optBoolean("urgent")) {
                item.remove("pending");
                put(item, "since", System.currentTimeMillis());
            }
            cancelAlerts(context, id);
            PrayerTimes.cancelNotification(context, id);
            if (object(item, "schedule").optBoolean("fromDone") && occurrence > 0
                    && occurrence != item.optLong("completionDue")) {
                put(item, "completed", System.currentTimeMillis());
                put(item, "completionDue", occurrence);
                put(item, "completionCount", item.optInt("completionCount") + 1);
            }
        }
        persist(context, item);
        refresh(context, false);
    }

    static void markRead(Context context, String id, long occurrence) {
        JSONObject item = get(context, id);
        if (item == null || !item.optBoolean("rotation") || item.optLong("pending") != occurrence) return;
        item.remove("pending");
        persist(context, item);
        cancelNotification(context, id, occurrence);
    }

    static boolean canOpen(JSONObject item, long occurrence) {
        return occurrence > 0 && (occurrence == item.optLong("current")
                || object(item, "upcoming").has(String.valueOf(occurrence)));
    }

    static boolean exact(Context context) {
        return Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean alarm = ALARM.equals(action);
        if (alarm || Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(action)) {
            finishInBackground(goAsync(), () -> refresh(context, !alarm));
        }
    }

    static void refresh(Context context, boolean recover) {
        context = context.getApplicationContext();
        long now = System.currentTimeMillis();
        long next = Long.MAX_VALUE;
        List<Delivery> alerts = new ArrayList<>();
        for (JSONObject item : all(context)) {
            if (!"schedule".equals(item.optString("reminderMode", "schedule"))) continue;
            if (item.optBoolean("urgent") && item.optLong("pending") > 0) continue;
            long oldCurrent = item.optLong("current");
            JSONObject rule = object(item, "schedule");
            long since = Math.min(now, item.optLong("since", now));
            ReminderSchedule.Plan plan = new ReminderSchedule(rule).plan(now, since,
                    item.optString("id").hashCode(), item.optLong("completed"), item.optLong("completionDue"));
            boolean exhausted = rule.optBoolean("fromDone") && rule.optInt("count") > 0
                    && item.optInt("completionCount") >= rule.optInt("count");
            long completionDue = item.optLong("completionDue");
            if (!exhausted) next = Math.min(next, plan.next);
            else if (completionDue > now) next = Math.min(next, completionDue);
            String id = item.optString("id");
            if (!item.optBoolean("rotation")) {
                long current = exhausted && completionDue <= now ? completionDue : plan.current;
                if (current > 0 && current != oldCurrent) {
                    put(item, "current", current);
                    cancelNotification(context, id, oldCurrent);
                    forgetPast(item, current);
                }
            }
            boolean finishedToday = item.optBoolean("stopForDay", true) && CollectionProgress.allRead(item, 0);
            if (finishedToday) item.remove("pending");
            if (finishedToday) {
                cancelAlerts(context, id);
            } else if (!recover && !exhausted && item.optBoolean("rotation")) {
                if (!item.has("pending") && !plan.deliveries.isEmpty()) {
                    ReminderSchedule.Due due = plan.deliveries.get(0);
                    if (item.optBoolean("urgent") || now < due.expires) alerts.add(new Delivery(context, item, due));
                }
            } else if (!recover && !exhausted) for (ReminderSchedule.Due due : plan.deliveries) {
                if (complete(item, due.occurrence)) continue;
                if (due.occurrence > now) {
                    put(object(item, "upcoming"), String.valueOf(due.occurrence), true);
                }
                if (item.optBoolean("must") || item.optBoolean("urgent") || now < due.expires) alerts.add(new Delivery(context, item, due));
            }
            if (plan.alert > 0 || oldCurrent != item.optLong("current") || recover || item.optLong("since") > now) {
                put(item, "since", now);
                persist(context, item);
            }
        }
        schedule(context, next);
        for (Delivery alert : alerts) deliver(alert);
    }

    private static void forgetPast(JSONObject item, long current) {
        JSONObject progress = object(item, "progress");
        JSONObject upcoming = object(item, "upcoming");
        for (Iterator<String> keys = progress.keys(); keys.hasNext();) {
            if (Long.parseLong(keys.next()) < current) keys.remove();
        }
        for (Iterator<String> keys = upcoming.keys(); keys.hasNext();) {
            if (Long.parseLong(keys.next()) <= current) keys.remove();
        }
    }

    private static void schedule(Context context, long next) {
        AlarmManager alarm = context.getSystemService(AlarmManager.class);
        Intent intent = new Intent(context, ReminderDelivery.class).setAction(ALARM);
        PendingIntent pending = PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE | (next == Long.MAX_VALUE ? PendingIntent.FLAG_NO_CREATE : 0));
        if (next == Long.MAX_VALUE) {
            if (pending != null) alarm.cancel(pending);
            return;
        }
        try {
            if (exact(context)) {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending);
                return;
            }
        } catch (SecurityException ignored) { }
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending);
    }

    private static final class Delivery {
        final Context context;
        final String id;
        final long occurrence, expires;

        Delivery(Context context, JSONObject item, ReminderSchedule.Due due) {
            this.context = context;
            id = item.optString("id");
            occurrence = due.occurrence;
            expires = due.expires;
        }

        Intent open() {
            return new Intent(context, MainActivity.class).setAction(OPEN)
                    .setClassName(context, context.getPackageName() + ".ReminderEntry")
                    .setData(Uri.fromParts("kld-reminder", id + "/" + occurrence, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
    }

    static void deliverPrayer(Context context, JSONObject item, long occurrence) {
        deliver(new Delivery(context, item, new ReminderSchedule.Due(occurrence, occurrence + 3_600_000L)));
    }

    private static void deliver(Delivery delivery) {
        JSONObject item = get(delivery.context, delivery.id);
        if (item == null || CollectionProgress.allRead(item, delivery.occurrence)
                || (item.optBoolean("urgent") && item.optLong("pending") > 0)) return;
        if (item.optBoolean("must") || item.optBoolean("urgent") || !overlayAvailable(delivery.context)) {
            sendNotification(delivery, item);
        } else {
            pills.add(delivery);
            showNextPill();
        }
    }

    private static boolean overlayAvailable(Context context) {
        return Settings.canDrawOverlays(context)
                && context.getSystemService(PowerManager.class).isInteractive()
                && !context.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private static void cancelAlerts(Context context, String id) {
        pills.removeIf(alert -> alert.id.equals(id));
        if (showing != null && showing.id.equals(id)) closePill();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        for (android.service.notification.StatusBarNotification notification : manager.getActiveNotifications()) {
            String tag = notification.getTag();
            if (tag != null && tag.startsWith(id + "/")) manager.cancel(tag, 1);
        }
    }

    private static void cancelNotification(Context context, String id, long occurrence) {
        if (occurrence > 0) context.getSystemService(NotificationManager.class).cancel(id + "/" + occurrence, 1);
    }

    private static String textFor(JSONObject item) {
        JSONArray entries = item.optJSONArray("entries");
        if (entries == null || entries.length() == 0) return "";
        if (!item.optBoolean("rotation")) {
            for (int i = 0; i < entries.length(); i++)
                if (CollectionProgress.remaining(item, i, item.optLong("current")) > 0) return entries.optString(i);
            return "";
        }
        JSONArray order = item.optJSONArray("order");
        int cursor = item.optInt("cursor");
        if (order == null || cursor >= order.length()) {
            List<Integer> indexes = new ArrayList<>();
            for (int i = 0; i < entries.length(); i++) indexes.add(i);
            if (item.optBoolean("shuffle")) {
                Collections.shuffle(indexes, new Random());
                if (indexes.size() > 1 && indexes.get(0) == item.optInt("lastIndex", -1)) {
                    Collections.swap(indexes, 0, 1);
                }
            }
            order = new JSONArray(indexes);
            put(item, "order", order);
            cursor = 0;
        }
        while (cursor < order.length() && CollectionProgress.remaining(item, order.optInt(cursor), item.optLong("current")) == 0) cursor++;
        if (cursor >= order.length()) {
            cursor = 0;
            while (cursor < order.length() && CollectionProgress.remaining(item, order.optInt(cursor), item.optLong("current")) == 0) cursor++;
        }
        if (cursor >= order.length()) return "";
        int index = order.optInt(cursor);
        String text = entries.optString(index);
        put(item, "cursor", cursor + 1);
        put(item, "lastIndex", index);
        put(item, "lastEntry", text);
        return text;
    }

    private static void recorded(Delivery alert, JSONObject item) {
        if (item.optBoolean("urgent")) {
            put(item, "current", alert.occurrence);
            put(item, "pending", alert.occurrence);
            persist(alert.context, item);
            return;
        }
        if (!item.optBoolean("rotation")) {
            if (!"schedule".equals(item.optString("reminderMode", "schedule"))) persist(alert.context, item);
            return;
        }
        cancelNotification(alert.context, alert.id, item.optLong("current"));
        put(item, "current", alert.occurrence);
        if (item.optBoolean("must")) put(item, "pending", alert.occurrence);
        persist(alert.context, item);
    }

    private static void sendNotification(Delivery alert, JSONObject item) {
        Context context = alert.context;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        boolean must = item.optBoolean("must") || item.optBoolean("urgent");
        String channel = must ? MUST_READ : GENTLE;
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(channel,
                    must ? "Must-Read reminders" : "Gentle reminders",
                    must ? NotificationManager.IMPORTANCE_HIGH : NotificationManager.IMPORTANCE_LOW));
        }
        boolean allowed = manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 26
                || manager.getNotificationChannel(channel).getImportance() != NotificationManager.IMPORTANCE_NONE);
        if (!allowed && !must) return;
        put(item, "current", alert.occurrence);
        textFor(item);
        recorded(alert, item);
        if (!allowed) return;
        String title = item.optString("title");
        PendingIntent open = PendingIntent.getActivity(context, 0, alert.open(), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = notification(context, channel)
                .setContentTitle(title).setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(must).setAutoCancel(!must).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_REMINDER);
        if (Build.VERSION.SDK_INT < 26 && must) builder.setDefaults(Notification.DEFAULT_SOUND);
        manager.notify(alert.id + "/" + alert.occurrence, 1, builder.build());
    }

    private static Notification.Builder notification(Context context, String channel) {
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, channel) : new Notification.Builder(context);
        return builder.setSmallIcon(R.drawable.ic_launcher_fg);
    }

    private static void showNextPill() {
        while (pill == null && !pills.isEmpty()) {
            Delivery alert = pills.remove();
            if (System.currentTimeMillis() >= alert.expires) continue;
            JSONObject item = get(alert.context, alert.id);
            if (item == null || CollectionProgress.allRead(item, alert.occurrence) || (!item.optBoolean("rotation") && complete(item, alert.occurrence))) continue;
            Context context = alert.context;
            if (!overlayAvailable(context)) {
                sendNotification(alert, item);
                continue;
            }
            put(item, "current", alert.occurrence);
            String text = textFor(item);
            TextView view = new PillView(context);
            int lineBreak = text.indexOf('\n');
            view.setText(lineBreak < 0 ? text : text.substring(0, lineBreak));
            view.setSingleLine(true);
            view.setEllipsize(android.text.TextUtils.TruncateAt.END);
            view.setTextColor(Color.BLACK);
            view.setTextSize(16);
            view.setMaxWidth(dp(context, 280));
            view.setMinHeight(dp(context, 48));
            view.setPadding(dp(context, 18), 0, dp(context, 18), 0);
            view.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable background = new GradientDrawable();
            background.setColor(Color.WHITE);
            background.setCornerRadius(dp(context, 28));
            view.setBackground(background);
            int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(-2, -2, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_SECURE,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.END;
            params.x = dp(context, 16);
            params.y = dp(context, 32);
            view.setOnClickListener(v -> {
                try { context.startActivity(alert.open()); } catch (RuntimeException ignored) { }
                closePill();
            });
            try {
                context.getSystemService(WindowManager.class).addView(view, params);
            } catch (RuntimeException unavailable) {
                sendNotification(alert, get(context, alert.id));
                continue;
            }
            pill = view;
            showing = alert;
            recorded(alert, item);
            int timeout = 8000;
            if (Build.VERSION.SDK_INT >= 29) timeout = context.getSystemService(AccessibilityManager.class)
                    .getRecommendedTimeoutMillis(timeout, AccessibilityManager.FLAG_CONTENT_TEXT
                            | AccessibilityManager.FLAG_CONTENT_CONTROLS);
            handler.postDelayed(close, Math.min(timeout, Math.max(1, alert.expires - System.currentTimeMillis())));
        }
    }

    private static final class PillView extends TextView {
        private float downX;

        PillView(Context context) { super(context); }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) downX = event.getRawX();
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                if (Math.abs(event.getRawX() - downX) > dp(getContext(), 32)) closePill();
                else performClick();
            }
            return true;
        }

        @Override public boolean performClick() { return super.performClick(); }
    }

    private static void closePill() {
        handler.removeCallbacks(close);
        if (pill != null) {
            if (pill.isAttachedToWindow()) {
                pill.getContext().getSystemService(WindowManager.class).removeViewImmediate(pill);
            }
            pill = null;
            showing = null;
        }
        showNextPill();
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
