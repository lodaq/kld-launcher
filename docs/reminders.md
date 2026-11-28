# Widgets and collection reminders

## Navigation and editing

Widgets contains three types: Collection, Prayer times, and Group. Add widget opens the type chooser. Reorder widgets uses Up/Down controls, saving each move immediately. Collections, groups, and prayer times can be interleaved; the Widgets page and each group have independent orders. New widgets append after the saved order; re-imports preserve it. Groups are named pages containing widgets and can contain nested groups. Each widget has settings for its title and parent group, plus Edit/Delete controls. Deleting a group moves its children to its parent page; deleting a collection cancels its alerts.

A Collection contains entries with text, repeat counts, optional descriptions, and source references. Each Collection has a Reminder On/Off setting. When On, its Schedule can use a clock time or a time after Fajr or Maghrib, and its Priority controls delivery. A Reminder is a Collection setting, never a separate widget. Entry metadata moves with entries when reordered and remains editable.

The Prayer times widget uses phone location and local timezone with the Egyptian Survey calculation. Collection reminders use the exact same calculation, with a selected offset of 0, 5, 10, 15, or 30 minutes after Fajr or Maghrib. Prayer-relative schedules support start and end dates, calendar repeats, and minute or random repeats within a required window ending at a chosen local time, including overnight windows. Location stays on the phone. Enable/disable reminders in each Collection's settings, not in Prayer times.

The first upgrade migrates imported collections into Duas & Azkar in their imported order. Morning and evening inherit the previous quiet azkar setting as reminders five minutes after Fajr/Maghrib; the other collections have no reminder. Existing scheduled text stays on the Widgets page as Collections with its content, schedule, and progress preserved.

Custom scheduled Collections can show all entries as a checklist or rotate entries in order/randomly. Editing text preserves progress for unchanged entries. Saving schedule changes replaces queued alerts.

## Scheduling

Use the supplied TickTick picker reference for calendar and repeat behavior in KLD's Android design. Include a date or date range, time and time zone, optional early alerts, and daily, weekly, monthly, yearly, and custom calendar repeats. Custom calendar repeats include interval and applicable weekday or monthly pattern choices, with an end of Never, On date, or After N occurrences. Calendar repeats follow the scheduled date by default. Checklists can explicitly repeat from completion. Interval repeats and random times are KLD options.

A calendar schedule can have additional times in its window. A checklist that repeats from completion uses a single time. An interval without a daily window runs continuously from its start time.

A daily time window such as 6–9 a.m. makes a standard reminder due at 6 a.m. and ends its Gentle pill availability at 9 a.m. An interval or random schedule can use a window to limit when it delivers. A random schedule specifies how many times per day it should deliver. Divide the available time into that many equal blocks and choose one random time in each block.

A date range limits the dates a schedule can start. An overnight time window belongs to the day it starts. For example, a December schedule with a 10 p.m.–1 a.m. window can deliver through 1 a.m. on January 1. A date-only reminder is due at 9 a.m. unless the user picks another time.

An early alert for a checklist opens the same occurrence as its future due-time alert and shares its progress. If a current checklist and a future checklist overlap, they keep their own progress. Widgets shows the current checklist until the future one becomes due, at which point any work done early carries forward. If the future checklist is finished early, skip its due-time alert.

Calendar times follow the phone's local time by default. The user can pin a schedule to a named time zone. Explain Android's exact-alarm access when the user sets a time-sensitive schedule. When access is unavailable, keep the schedule enabled and indicate that deliveries may be delayed.

## Delivery and reading

- **Gentle** uses a floating pill when the phone is unlocked and Android permits it. The pill previews the first line. Tap to open the text, swipe to close the pill, or wait eight seconds for it to close. Respect Android's accessibility timeout. The text stays available in Widgets. Use a quiet notification when the phone is locked or the pill is unavailable.
- **Must-Read** uses an audible Android notification, subject to system settings. Its delivery stays pending in Widgets if the Android notification is cleared. Finish every entry to complete a checklist. Use **Mark as read** to acknowledge the current rotating entry. If another rotating delivery is due while an entry is unread, keep the pending entry and skip the new alert.
- Lock-screen notifications expose the title. The full text is available after unlock.
- Show one Gentle pill at a time. When a pill closes, show the next queued pill if its delivery window is still open.
- After a period when the phone could not deliver reminders, surface the latest due checklist in Widgets. Skip missed rotating alerts and resume at the next scheduled time. Advance entry order only when an entry is delivered.

Delivery outside the launcher uses the exception to KLD's background-work budget in [ADR 0003](./adr/0003-scheduled-reminder-delivery.md).

## Local collection import

Widgets → Add widget → Collection → Import local file accepts JSON with a `collections` array (up to 2 MB). Each collection needs a unique `id`, `title`, `count`, and `entries`; each entry needs `arabic`, positive `repeatCount`, and a `sourceReference` array. Optional descriptions are displayed. Matching IDs update content while preserving widget placement and reminder settings; other collections are preserved. The entire file is validated before saving in private phone storage.

Collections share repetition and completion controls: tapping the full entry or Read once decreases its remaining count; the final tap (Finished) hides it. Stop after completing today is available on every Collection and defaults to On. Progress survives app restarts, completed entries are skipped by rotating reminders, and completing a Collection suppresses its reminders until the next local day. Turning the option Off resets scheduled progress for each occurrence; collections without a scheduled occurrence track the local day.
