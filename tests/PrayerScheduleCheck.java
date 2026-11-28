package app.kld.launcher;

import java.util.Calendar;
import java.util.TimeZone;
import org.json.JSONObject;

public final class PrayerScheduleCheck {
    public static void main(String[] args) throws Exception {
        Calendar day = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        day.clear();
        day.set(2026, Calendar.NOVEMBER, 28);
        int start = ReminderSchedule.day(day.getTimeInMillis(), TimeZone.getTimeZone("UTC"));
        JSONObject rule = new JSONObject().put("start", start).put("repeat", ReminderSchedule.DAILY).put("step", 2).put("count", 3);
        ReminderSchedule schedule = new ReminderSchedule(rule);
        check(schedule.nextCalendarDay(start + 1) == start + 2, "Every other day");
        check(schedule.nextCalendarDay(start + 5) == -1, "Occurrence limit");
        rule.remove("count");
        rule.put("end", start + 3);
        check(schedule.nextCalendarDay(start + 3) == -1, "End date");
        rule.remove("end");
        rule.put("repeat", ReminderSchedule.ONCE);
        check(schedule.nextCalendarDay(start) == start && schedule.nextCalendarDay(start + 1) == -1, "One date");
        rule.put("repeat", ReminderSchedule.WEEKLY).put("step", 1).put("weekdays", 1 << Calendar.MONDAY - 1);
        check(schedule.nextCalendarDay(start) == start + 2, "Selected weekday");
        int[] interval = ReminderSchedule.prayerWindowOffsets(ReminderSchedule.INTERVAL, 20, 65, 42, start);
        check(java.util.Arrays.equals(interval, new int[]{0, 20, 40, 60}), "Minute intervals stay in window");
        int[] random = ReminderSchedule.prayerWindowOffsets(ReminderSchedule.RANDOM, 4, 65, 42, start);
        check(random.length == 4 && random[0] >= 0 && random[3] < 65 && random[0] < random[1]
                && random[1] < random[2] && random[2] < random[3], "Random times stay ordered in window");
        check(java.util.Arrays.equals(random, ReminderSchedule.prayerWindowOffsets(ReminderSchedule.RANDOM, 4, 65, 42, start)), "Random times are stable");
        System.out.println("PASS: prayer calendar dates, repeat intervals, weekdays, limits, and window offsets");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
