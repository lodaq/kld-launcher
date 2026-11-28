package app.kld.launcher;

import java.util.Calendar;
import java.util.ArrayList;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Random;
import java.util.TimeZone;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;

final class ReminderSchedule {
    static final int ONCE = 0, DAILY = 1, WEEKLY = 2, MONTHLY = 3, YEARLY = 4, INTERVAL = 5, RANDOM = 6;
    static final String[] REPEATS = {"None", "Daily", "Weekly", "Monthly", "Yearly", "Minutes", "Random times"};
    static final long MINUTE = 60_000L;
    static final long DAY = 1_440 * MINUTE;
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private final JSONObject data;
    final TimeZone zone;

    ReminderSchedule(JSONObject data) {
        this.data = data;
        String name = data.optString("zone");
        zone = name.isEmpty() ? TimeZone.getDefault() : TimeZone.getTimeZone(name);
    }

    static int day(long instant, TimeZone zone) {
        return (int) Math.floorDiv(instant + zone.getOffset(instant), DAY);
    }

    static Calendar date(int day) {
        Calendar date = new GregorianCalendar(UTC);
        date.setTimeInMillis(day * DAY);
        return date;
    }

    long time(int day, int minute) {
        Calendar fields = date(day + Math.floorDiv(minute, 1440));
        Calendar local = new GregorianCalendar(zone);
        local.clear();
        int clock = Math.floorMod(minute, 1440);
        local.set(fields.get(Calendar.YEAR), fields.get(Calendar.MONTH), fields.get(Calendar.DAY_OF_MONTH),
                  clock / 60, clock % 60);
        return local.getTimeInMillis();
    }

    static final class Plan {
        long current, next = Long.MAX_VALUE;
        long alert;
        final List<Due> deliveries = new ArrayList<>();
        final long now, since;

        Plan(long now, long since) {
            this.now = now;
            this.since = since;
        }

        void consider(long at, long due, long end) {
            if (at > now) next = Math.min(next, at);
            else if (at > since && at >= alert) {
                if (at > alert) deliveries.clear();
                alert = at;
                for (Due existing : deliveries) if (existing.occurrence == due) return;
                deliveries.add(new Due(due, end));
            }
        }
    }

    static final class Due {
        final long occurrence, expires;

        Due(long occurrence, long expires) {
            this.occurrence = occurrence;
            this.expires = expires;
        }
    }

    Plan plan(long now, long since, long seed, long completed, long completedDue) {
        Plan plan = new Plan(now, since);
        int start = data.optInt("start");
        int end = Math.min(data.optInt("end", Integer.MAX_VALUE), data.optInt("stop", Integer.MAX_VALUE));
        int repeat = data.optInt("repeat");
        int step = Math.max(1, data.optInt("step", 1));
        int count = data.optInt("count");
        int today = day(now, zone);
        boolean fromDone = data.optBoolean("fromDone");
        int from = startMinute(data);
        int until = data.optInt("until", -1);
        if (repeat == INTERVAL && until < 0) return continuous(plan, start, end, from, step, count);
        int width = until < 0 ? 1440 - from : Math.floorMod(until - from, 1440);
        TreeSet<Integer> times = new TreeSet<>();
        times.add(from);
        JSONArray additional = data.optJSONArray("times");
        if (repeat < INTERVAL && !fromDone && additional != null) {
            for (int i = 0; i < additional.length(); i++) {
                int minute = additional.optInt(i);
                int distance = until < 0 ? minute - from : Math.floorMod(minute - from, 1440);
                if (until < 0 || distance < width) times.add(from + distance);
            }
        }
        JSONArray offsets = data.optJSONArray("early");
        int maxEarly = 0;
        if (repeat >= INTERVAL) offsets = null;
        if (offsets != null) for (int i = 0; i < offsets.length(); i++) maxEarly = Math.max(maxEarly, offsets.optInt(i));
        if (fromDone && completed > 0) {
            start = day(completed, zone);
            if (completedDue <= now) plan.current = completedDue;
            else plan.next = completedDue;
        }
        Calendar anchor = date(start);
        int first = repeat >= INTERVAL ? Math.max(start, today - 1) : start;
        long used = 0;
        if (first > start && count > 0) {
            int slots = repeat == INTERVAL ? (width + step - 1) / step : Math.min(width, step);
            used = (long) (first - start) * slots;
        }
        for (int d = first; d <= end; d = nextDay(d, start, repeat, step)) {
            if (repeat == ONCE && d != start) break;
            Calendar candidate = date(d);
            if (!matches(repeat, step, d - start, anchor, candidate)) continue;
            if (plan.next != Long.MAX_VALUE && time(d, 0) - maxEarly * MINUTE > plan.next) break;
            if (fromDone && completed > 0 && (d == start || time(d, from) <= completedDue)) continue;
            if (count > 0 && used >= count) break;
            if (repeat == INTERVAL || repeat == RANDOM) {
                int slots = repeat == INTERVAL ? (width + step - 1) / step : Math.min(width, step);
                Random random = repeat == RANDOM ? new Random(seed ^ (d * 0x9E3779B97F4A7C15L)) : null;
                for (int i = 0; i < slots && (count == 0 || used < count); i++, used++) {
                    int begin = i * width / slots;
                    int span = (i + 1) * width / slots - begin;
                    int offset = repeat == INTERVAL ? i * step : begin + random.nextInt(span);
                    int boundary = repeat == INTERVAL ? Math.min(width, offset + step) : begin + span;
                    long due = time(d, from + offset);
                    long expires = time(d, from + boundary);
                    if (due <= now) plan.current = Math.max(due, plan.current);
                    plan.consider(due, due, expires);
                }
            } else {
                for (int minute : times) {
                    if (count > 0 && used >= count) break;
                    used++;
                    long due = time(d, minute);
                    if (due <= now) plan.current = Math.max(plan.current, due);
                    long expires = until < 0 ? due + 60 * MINUTE : time(d, from + width);
                    plan.consider(due, due, expires);
                    if (offsets != null) for (int i = 0; i < offsets.length(); i++) {
                        int minutes = offsets.optInt(i);
                        if (minutes > 0) {
                            // Whole-day offsets keep the same local time through clock changes.
                            long early = minutes % 1440 == 0 ? time(d - minutes / 1440, minute) : due - minutes * MINUTE;
                            plan.consider(early, due, early + 60 * MINUTE);
                        }
                    }
                }
                if (fromDone) break;
            }
        }
        return plan;
    }

    static int[] prayerWindowOffsets(int repeat, int step, int width, long seed, int day) {
        if (width <= 0) return new int[0];
        int slots = repeat == INTERVAL ? (width + step - 1) / step : Math.min(width, step);
        int[] offsets = new int[slots];
        Random random = repeat == RANDOM ? new Random(seed ^ (day * 0x9E3779B97F4A7C15L)) : null;
        for (int i = 0; i < slots; i++) {
            int begin = i * width / slots;
            int span = (i + 1) * width / slots - begin;
            offsets[i] = repeat == INTERVAL ? i * step : begin + random.nextInt(span);
        }
        return offsets;
    }

    int nextCalendarDay(int from) {
        int start = data.optInt("start");
        int end = Math.min(data.optInt("end", Integer.MAX_VALUE), data.optInt("stop", Integer.MAX_VALUE));
        int repeat = data.optInt("repeat");
        int step = Math.max(1, data.optInt("step", 1));
        int limit = data.optInt("count");
        if (repeat < ONCE || repeat > YEARLY) return -1;
        Calendar anchor = date(start);
        int used = 0;
        for (int d = start; d <= end; d = nextDay(d, start, repeat, step)) {
            if (repeat == ONCE && d != start) break;
            if (!matches(repeat, step, d - start, anchor, date(d))) continue;
            if (limit > 0 && ++used > limit) break;
            if (d >= from) return d;
        }
        return -1;
    }

    static int startMinute(JSONObject data) {
        return data.optInt("time", data.optInt("repeat") >= INTERVAL ? 0 : 540);
    }

    private Plan continuous(Plan plan, int start, int end, int from, int step, int count) {
        long first = time(start, from);
        long period = step * MINUTE;
        long limit = end == Integer.MAX_VALUE ? Long.MAX_VALUE : time(end + 1, 0);
        if (count > 0) limit = Math.min(limit, first + count * period);
        if (plan.now < first) {
            if (first < limit) plan.next = first;
            return plan;
        }
        long last = first + ((Math.min(plan.now, limit - 1) - first) / period) * period;
        if (last < limit) {
            plan.current = last;
            plan.consider(last, last, Math.min(last + period, limit));
        }
        if (last + period < limit) plan.next = last + period;
        return plan;
    }

    private int nextDay(int day, int start, int repeat, int step) {
        if (repeat == DAILY) return day + step;
        if (repeat == WEEKLY) {
            int weekday = date(day).get(Calendar.DAY_OF_WEEK);
            return day + (weekday == Calendar.SATURDAY ? (step - 1) * 7 + 1 : 1);
        }
        if (repeat != MONTHLY && repeat != YEARLY) return day + 1;
        Calendar current = date(day);
        if (!matches(repeat, step, day - start, date(start), current)
                && current.get(Calendar.DAY_OF_MONTH) < current.getActualMaximum(Calendar.DAY_OF_MONTH)) {
            return day + 1;
        }
        current.set(Calendar.DAY_OF_MONTH, 1);
        current.add(Calendar.MONTH, repeat == MONTHLY ? step : step * 12);
        return (int) (current.getTimeInMillis() / DAY);
    }

    private boolean matches(int repeat, int step, int days, Calendar anchor, Calendar candidate) {
        switch (repeat) {
            case DAILY:
                return days % step == 0;
            case WEEKLY:
                int weekday = candidate.get(Calendar.DAY_OF_WEEK) - 1;
                int anchorWeekday = anchor.get(Calendar.DAY_OF_WEEK) - 1;
                int weekdays = data.optInt("weekdays", 1 << anchorWeekday);
                return (days + anchorWeekday) / 7 % step == 0 && (weekdays & (1 << weekday)) != 0;
            case MONTHLY:
                int months = (candidate.get(Calendar.YEAR) - anchor.get(Calendar.YEAR)) * 12
                        + candidate.get(Calendar.MONTH) - anchor.get(Calendar.MONTH);
                if (months % step != 0) return false;
                int date = candidate.get(Calendar.DAY_OF_MONTH);
                if (data.optBoolean("ordinal")) {
                    return candidate.get(Calendar.DAY_OF_WEEK) == anchor.get(Calendar.DAY_OF_WEEK)
                            && (date - 1) / 7 == (anchor.get(Calendar.DAY_OF_MONTH) - 1) / 7;
                }
                return sameMonthDay(anchor, candidate);
            case YEARLY:
                return (candidate.get(Calendar.YEAR) - anchor.get(Calendar.YEAR)) % step == 0
                        && anchor.get(Calendar.MONTH) == candidate.get(Calendar.MONTH)
                        && sameMonthDay(anchor, candidate);
            default:
                return true;
        }
    }

    private static boolean sameMonthDay(Calendar anchor, Calendar candidate) {
        return candidate.get(Calendar.DAY_OF_MONTH) == Math.min(anchor.get(Calendar.DAY_OF_MONTH),
                candidate.getActualMaximum(Calendar.DAY_OF_MONTH));
    }
}
