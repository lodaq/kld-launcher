package app.kld.launcher;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.os.Build;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.TimeZone;

public final class PrayerTimes extends BroadcastReceiver {
    private static final String ALARM = "app.kld.launcher.PRAYER_ALARM";
    private static final String CHANNEL = "azkar_after_prayer";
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
        TimeZone zone = TimeZone.getDefault();
        Calendar day = Calendar.getInstance(zone);
        day.setTimeInMillis(now);
        for (int offset = 0; offset < 2; offset++) {
            Calendar date = (Calendar) day.clone();
            date.add(Calendar.DAY_OF_YEAR, offset);
            int[] times = calculate(date, location.getLatitude(), location.getLongitude(), zone);
            Next earliest = null;
            for (org.json.JSONObject item : collections) {
                int prayer = item.optString("reminderMode").equals("fajr") ? 0 : 4;
                Calendar at = (Calendar) date.clone();
                at.set(Calendar.HOUR_OF_DAY, times[prayer] / 60);
                at.set(Calendar.MINUTE, times[prayer] % 60);
                at.set(Calendar.SECOND, 0);
                at.set(Calendar.MILLISECOND, 0);
                at.add(Calendar.MINUTE, item.optInt("offset", 5));
                if (at.getTimeInMillis() > now && (earliest == null || at.getTimeInMillis() < earliest.when))
                    earliest = new Next(at.getTimeInMillis(), item.optString("id"));
            }
            if (earliest != null) return earliest;
        }
        return null;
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
        if (item != null && ("fajr".equals(item.optString("reminderMode"))
                || "maghrib".equals(item.optString("reminderMode")))) {
            notifyAzkar(context, item);
            // Deliver every collection due at the same prayer, not just the first one.
            for (org.json.JSONObject other : ReminderDelivery.all(context)) {
                if (!other.optString("id").equals(id)
                        && other.optString("reminderMode").equals(item.optString("reminderMode"))
                        && other.optInt("offset", 5) == item.optInt("offset", 5)) notifyAzkar(context, other);
            }
        }
        schedule(context);
    }

    private static void notifyAzkar(Context context, org.json.JSONObject item) {
        if (item.optBoolean("stopForDay", true) && CollectionProgress.allRead(item, 0)) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "أذكار بعد الصلاة",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null, null);
            channel.enableVibration(false);
            manager.createNotificationChannel(channel);
        }
        String title = item.optString("title"), id = item.optString("id");
        Intent open = new Intent(context, MainActivity.class).setAction(ReminderDelivery.OPEN)
                .setClassName(context, context.getPackageName() + ".ReminderEntry")
                .setData(android.net.Uri.fromParts("kld-reminder", id + "/0", null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent tap = PendingIntent.getActivity(context, id.hashCode(), open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        manager.notify("collection:" + id, 0, builder.setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title).setContentText("حان وقت الأذكار")
                .setContentIntent(tap).setAutoCancel(true)
                .setDefaults(0).setPriority(Notification.PRIORITY_LOW).build());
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
