# kld launcher

An Android home launcher that shows a plain list of app names, most used first by default, plus a small dock of icons. Built to be as fast and as small as possible.

## Language

**App**:
One launcher entry, identified by its component. An installed package with two launcher entries is two Apps, and each can be docked separately.
_Avoid_: Application, package, shortcut

**App list**:
The scrolling list of app names, sorted by launch count or A to Z, with blocked Apps at the bottom. Holds every App that is not in the Dock.
_Avoid_: Drawer, menu, home screen

**Dock**:
The fixed bar at the bottom of the screen. Shows icons only: the Settings button and up to five Docked apps. Dock positions are sorted in Settings.
_Avoid_: Taskbar, favourites, shelf

**Dock slot**:
One of the five positions in the Dock that can hold a Docked app. Slots fill left to right with no gaps.
_Avoid_: Cell, pin

**Docked app**:
An App that currently lives in the Dock (pinned from the App long-press menu). An App is in the Dock or in the App list, never both.
_Avoid_: Pinned app, favourite

**Settings button**:
The permanent gear in the Dock. It is not an App, does not use a Dock slot, and its position in the Dock can be sorted in Settings.
_Avoid_: Gear icon, menu button

**Widget**:
A Collection, Prayer times, or Group on the Widgets page or inside a Group. Each widget has its own settings and can be edited, moved, or deleted.

**Collection**:
A group of text entries, with repeat counts, optional descriptions, and source references. A Collection can have a Reminder or no Reminder. Imported Arabic azkar and user-created text use the same Collection widget.

**Collection entry**:
One piece of text in a Collection, with a repeat count and optional description and source references.

**Group**:
A named page containing widgets, including other Groups. Deleting a Group moves its widgets to its parent page.

**Prayer times**:
A widget showing the day's prayer times calculated from the phone's location and local time zone. Collection reminders after Fajr or Maghrib use these same calculations.

**Reminder**:
An optional setting of a Collection, not a widget type. Its Schedule can use a clock time or a time after Fajr or Maghrib.

**Schedule**:
The dates, times, or repeat intervals that determine when a Collection's Reminder is due.

**Priority**:
How a scheduled collection Reminder calls for attention. Gentle uses a floating pill while the phone is in use and a quiet notification when the phone is locked or the pill is unavailable. Must-Read uses an audible alert and keeps the delivery pending until the user handles it. Urgent keeps the launcher on the entire collection until it is complete; Android system controls and other apps may still be accessible.

Collections share repetition and completion controls: tapping the full entry or the minus button decreases its remaining count; the checkmark finishes all remaining repetitions for that entry. Stop after completing today is available on every Collection and defaults to On. Progress survives app restarts, completed entries are skipped by rotating reminders, and completing a Collection suppresses its reminders until the next local day. Turning the option Off resets scheduled progress for each occurrence; collections without a scheduled occurrence track the local day.
