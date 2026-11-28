package app.kld.launcher;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.TimeZone;

public final class PrayerTimes extends BroadcastReceiver {
    private static final String ALARM = "app.kld.launcher.PRAYER_ALARM";
    private static final double FAJR_ANGLE = 19.5, ISHA_ANGLE = 17.5;

    static android.content.SharedPreferences store(Context context) {
        return context.getSharedPreferences("prayer_times", Context.MODE_PRIVATE);
    }

    static Location saved(Context context) {
        android.content.SharedPreferences p = store(context);
        if (!p.contains("latitude") || !p.contains("longitude")) return null;
        Location location = new Location("saved");
        location.setLatitude(p.getFloat("latitude", 0));
        location.setLongitude(p.getFloat("longitude", 0));
        return location;
    }

    static void save(Context context, Location location) {
        store(context).edit().putFloat("latitude", (float) location.getLatitude())
                .putFloat("longitude", (float) location.getLongitude()).apply();
        ReminderDelivery.runInBackground(() -> schedule(context.getApplicationContext()));
    }

    static void schedule(Context context) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        Next next = next(context, System.currentTimeMillis());
        if (next == null) {
            Intent cancelIntent = new Intent(context, PrayerTimes.class).setAction(ALARM);
            PendingIntent cancel = PendingIntent.getBroadcast(context, 0, cancelIntent,
                    PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
            if (cancel != null) alarms.cancel(cancel);
            return;
        }
        Intent intent = new Intent(context, PrayerTimes.class).setAction(ALARM);
        intent.putExtra("collection", next.id);
        intent.putExtra("when", next.when);
        PendingIntent pending = PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try { alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.when, pending); }
        catch (SecurityException ignored) { alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.when, pending); }
    }

    static void cancelNotification(Context context, String id) {
        context.getSystemService(NotificationManager.class).cancel("collection:" + id, 0);
    }

    private static final class Next {
        final long when;
        final String id;
        Next(long when, String id) { this.when = when; this.id = id; }
    }

    private static Next next(Context context, long now) {
        Location location = saved(context);
        if (location == null) return null;
        java.util.List<org.json.JSONObject> collections = ReminderDelivery.all(context);
        collections.removeIf(item -> {
            String mode = item.optString("reminderMode");
            return !mode.equals("fajr") && !mode.equals("maghrib");
        });
        if (collections.isEmpty()) return null;
        Next earliest = null;
        for (org.json.JSONObject item : collections) {
            long when = nextPrayer(item, location, now);
            if (when > 0 && (earliest == null || when < earliest.when))
                earliest = new Next(when, item.optString("id"));
        }
        return earliest;
    }

    private static long nextPrayer(org.json.JSONObject item, Location location, long now) {
        TimeZone zone = TimeZone.getDefault();
        int today = ReminderSchedule.day(now, zone);
        org.json.JSONObject rule = item.optJSONObject("schedule");
        ReminderSchedule calendar = rule != null && rule.optBoolean("prayerDates") ? new ReminderSchedule(rule) : null;
        int repeat = rule == null ? ReminderSchedule.DAILY : rule.optInt("repeat", ReminderSchedule.DAILY);
        boolean windowed = calendar != null && repeat >= ReminderSchedule.INTERVAL;
        int limit = windowed ? rule.optInt("count") : 0;
        int from = windowed && limit > 0 ? rule.optInt("start") : today - 1;
        int end = windowed ? Math.min(rule.optInt("end", Integer.MAX_VALUE), rule.optInt("stop", Integer.MAX_VALUE)) : Integer.MAX_VALUE;
        int used = 0;
        while (true) {
            int day = windowed ? Math.max(from, rule.optInt("start")) : calendar == null ? from : calendar.nextCalendarDay(from);
            if (day < 0 || day > end) return 0;
            Calendar date = Calendar.getInstance(zone);
            Calendar fields = ReminderSchedule.date(day);
            date.clear();
            date.set(fields.get(Calendar.YEAR), fields.get(Calendar.MONTH), fields.get(Calendar.DAY_OF_MONTH));
            int[] times = calculate(date, location.getLatitude(), location.getLongitude(), zone);
            int prayer = item.optString("reminderMode").equals("fajr") ? 0 : 4;
            int startMinute = times[prayer] + item.optInt("offset", 5);
            int[] offsets = {0};
            if (windowed) {
                int width = Math.floorMod(rule.optInt("until") - startMinute, 1440);
                if (width == 0) width = 1440;
                offsets = ReminderSchedule.prayerWindowOffsets(repeat, Math.max(1, rule.optInt("step", 1)), width,
                        item.optString("id").hashCode(), day);
            }
            for (int offset : offsets) {
                if (limit > 0 && used++ >= limit) return 0;
                Calendar at = (Calendar) date.clone();
                at.add(Calendar.MINUTE, startMinute + offset);
                long when = at.getTimeInMillis();
                if (when > now) return when;
            }
            from = day + 1;
        }
    }

    @Override public void onReceive(Context context, Intent intent) {
        ReminderDelivery.finishInBackground(goAsync(), () -> receive(context, intent));
    }

    private static void receive(Context context, Intent intent) {
        if (!ALARM.equals(intent.getAction())) {
            schedule(context);
            return;
        }
        String id = intent.getStringExtra("collection");
        org.json.JSONObject item = ReminderDelivery.get(context, id);
        long when = intent.getLongExtra("when", 0);
        Location location = saved(context);
        if (location != null && when > 0 && item != null && nextPrayer(item, location, when - 1) == when && ("fajr".equals(item.optString("reminderMode"))
                || "maghrib".equals(item.optString("reminderMode")))) {
            notifyAzkar(context, item, when);
            // Deliver every collection due at the same prayer, not just the first one.
            for (org.json.JSONObject other : ReminderDelivery.all(context)) {
                if (!other.optString("id").equals(id)
                        && (other.optString("reminderMode").equals("fajr") || other.optString("reminderMode").equals("maghrib"))
                        && nextPrayer(other, location, when - 1) == when) notifyAzkar(context, other, when);
            }
        }
        schedule(context);
    }

    private static void notifyAzkar(Context context, org.json.JSONObject item, long when) {
        if (item.optBoolean("stopForDay", true) && CollectionProgress.allRead(item, 0)) return;
        ReminderDelivery.deliverPrayer(context, item, when);
    }

    static int[] calculate(Calendar localDate, double latitude, double longitude, TimeZone zone) {
        Calendar utc = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        utc.clear();
        utc.set(localDate.get(Calendar.YEAR), localDate.get(Calendar.MONTH), localDate.get(Calendar.DAY_OF_MONTH), 12, 0);
        double days = utc.getTimeInMillis() / 86_400_000.0 - 10957.5;
        double meanLongitude = radians(mod(280.460 + 0.9856474 * days, 360));
        double anomaly = radians(mod(357.528 + 0.9856003 * days, 360));
        double ecliptic = meanLongitude + radians(1.915) * Math.sin(anomaly)
                + radians(0.020) * Math.sin(2 * anomaly);
        double obliquity = radians(23.439 - 0.0000004 * days);
        double declination = Math.asin(Math.sin(obliquity) * Math.sin(ecliptic));
        double rightAscension = Math.atan2(Math.cos(obliquity) * Math.sin(ecliptic), Math.cos(ecliptic));
        double equation = normalizeDegrees(Math.toDegrees(meanLongitude - rightAscension)) * 4;
        long noonMillis = utc.getTimeInMillis();
        int offset = zone.getOffset(noonMillis) / 60_000;
        double noon = 720 - 4 * longitude - equation + offset;
        double lat = radians(latitude);
        int fajr = minute(noon - hourAngle(lat, declination, -FAJR_ANGLE) * 4);
        int sunrise = minute(noon - hourAngle(lat, declination, -0.833) * 4);
        int dhuhr = minute(noon + 2);
        double asrAltitude = Math.toDegrees(Math.atan(1.0 / (1 + Math.tan(Math.abs(lat - declination)))));
        int asr = minute(noon + hourAngle(lat, declination, asrAltitude) * 4);
        int maghrib = minute(noon + hourAngle(lat, declination, -0.833) * 4);
        int isha = minute(noon + hourAngle(lat, declination, -ISHA_ANGLE) * 4);
        return new int[]{fajr, sunrise, dhuhr, asr, maghrib, isha};
    }

    private static double hourAngle(double latitude, double declination, double altitude) {
        double numerator = Math.sin(radians(altitude)) - Math.sin(latitude) * Math.sin(declination);
        double denominator = Math.cos(latitude) * Math.cos(declination);
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, numerator / denominator))));
    }

    private static int minute(double value) { return Math.floorMod((int) Math.round(value), 1440); }
    private static double radians(double degrees) { return Math.toRadians(degrees); }
    private static double mod(double value, double divisor) { return value - divisor * Math.floor(value / divisor); }
    private static double normalizeDegrees(double degrees) {
        while (degrees > 180) degrees -= 360;
        while (degrees < -180) degrees += 360;
        return degrees;
    }
}
