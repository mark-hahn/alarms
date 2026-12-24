# alarms architecture

Java classes in `app/src/main/java/com/hahnca/alarms/`, layouts `res/layout/main.xml`, `edit.xml` and `confirm.xml` (Del's pop-up),
app icon `res/drawable/ic_launcher.xml` (adaptive; vector clock in `ic_launcher_clock.xml`).
The app is labelled "Alarms", package `com.hahnca.alarms` (renamed from `com.hahnca.lock2`; changing the
package installs a second app and loses the alarms, since they live in the app's private prefs).
No dependencies: framework `Activity`/`Dialog`/`Service` and `org.json`, so the APK is ~25 KB and
installs over usbipd.

## Files

- **AlarmMath** — pure Java, no Android: `nextOccurrence(h, m, days, after)`, the keypad time entry
  (`typeDigit`, `backspace`, `show`), `hhmm`, `untilText` (the dialog's countdown), `countdownText` (`M:SS` snooze countdown), and the weekday labels shared by the list and the dialog
  (`dayOrder`, `dayLabel`). Self-check: `java -ea app/src/main/java/com/hahnca/alarms/AlarmMath.java`.
- **Alarm** — one alarm (`id, name, h, m, days, enabled, at`) and the list, kept as JSON in
  SharedPreferences `alarms` / `list`; `load()` returns it sorted by time of day, equal times by id. `days` = bits `1 << (Calendar.DAY_OF_WEEK - 1)` (no day ticked =
  never rings, the time shows grey). `enabled` = the dialog's On/Off (JSON key `on`, absent in lists
  saved before it existed = on); an Off alarm stays in the list with `at = 0`, and `restore()` must
  not re-arm it. `skipUntil` (JSON `skip`) = skip-next: the dialog's Skip Next sets it to
  the ring that is due; `at` then moves to the first ring after it (`AlarmMath.nextRing`), so
  the skipped one never fires, and `isSkipping()` (= `skipUntil` still ahead) ends by itself once that
  time has passed: nothing is written back, the alarm is simply On again. `at` = next ring in epoch ms (a snooze moves it). `snoozed` (JSON `snz`) = `at` is a snooze: the app's
  snooze mode. Set by `snooze`, which keeps only ONE snoozed alarm (the earliest `at`; ties = first in list):
  any later one is `reschedule()`d, i.e. back to its normal schedule; in practice that is only alarms that
  rang together and were snoozed together. Cleared by `reschedule()` (so by every time/day/On/Off edit),
  by `takeDue` (any alarm going off ends snooze mode: every snoozed alarm, the ringing one or another,
  goes back to its schedule; SNOOZE on the ringing alarm restarts it) and by `restore` (its time passed
  while the phone was off). Every change
  goes through `store()`, which also arms ONE system alarm (`setAlarmClock`) for the soonest `at`.
  `add / update / delete / takeDue / snooze / snoozed / unsnooze / restore`.
- **AlarmService** — started by that system alarm (`getForegroundService` PendingIntent).
  `takeDue` returns the due alarms and moves each on to its next day; their ids go into the static
  `sounding` set (`isRinging()`), and a `mediaPlayback` foreground service plays a looping `USAGE_ALARM`
  ringtone. No notification action buttons: uses a silent deferred channel (`alarm_quiet`, `IMPORTANCE_LOW`)
  whenever `MainActivity` is already open (`MainActivity.current`) or the phone is unlocked (never drops
  down a heads-up banner); uses `alarm` (`IMPORTANCE_HIGH` + `fullScreenIntent`) only when locked/asleep
  so Android wakes the screen, then downgrades it to `alarm_quiet` as soon as `MainActivity` resumes
  (`onActivityShown()`). `STOP` silences and stops the service (snooze re-arming is done in `MainActivity`).
- **MainActivity** — two screens in `main.xml`, picked by `refresh()` (1 s tick, aligned to whole seconds while snoozing):
  - `alert` (snooze/stop screen, shown while an alarm rings or is snoozed — whether locked or unlocked):
    four equal 25% rows — current `TextClock`, alarm name (ringing alarms joined with `", "`, or the snoozed
    alarm's name; blank if unnamed), snooze countdown (`M:SS`, blank while ringing), and side-by-side
    SNOOZE / STOP buttons. While ringing, tapping anywhere outside STOP snoozes; while snoozing, only
    each SNOOZE press adds 10 min to the snooze time. STOP stops the ring or ends the snooze (`Alarm.unsnooze`) and
    finishes the activity (never returns to the list). Back removes the screen to reveal what was
    underneath (keeping any snooze running). If `EditDialog` is open when an alarm rings, it is
    dismissed (saving edits via its dismiss listener).
  - `home` (unlocked, neither ringing nor snoozed): scrolling alarm list, two lines per alarm (name + time;
    then Su..Sa with the alarm's days bright and the others dim; a skipping alarm gets a third line,
    "Skipping next.", and all its text red; an Off alarm's whole row is greyed out; `nextSkipEnd` makes
    the tick rebuild the list when the skipped time passes; tap a row: EditDialog), `+` (adds "New Alarm"
    at the next full hour, every day, and opens it), and the system-wide next alarm (`getNextAlarmClock`,
    so Clock-app alarms count; two lines: `"Next Alarm:"` in amber + our alarm's name in white, and `"EEE HH:mm in h hrs and m mins"` in white).
- **EditDialog** — live edits, no save button: name (EditText that is only focusable after a
  tap), time (text; tap opens the dialog's own big keypad with a backspace key right of 0, entry rules in AlarmMath; starts with the alarm's current time (4 digits), the place the next digit goes in black on amber (`AlarmMath.nextPlace`), so typing a digit starts over left to right, backspace trims from the right, and closing without typing keeps the time; saved when all four are in, or as shown ("7" -> 07:00) when the entry closes half typed (Close, Back, tap on name or On/Off)), day
  checkboxes, then All Days | Skip Next side by side (Skip Next toggles the skip; light grey with red text while skipping; the dialog stays live, and a time or day edit moves the skip to the new next ring, in `save`), a "Next alarm: h hrs and m mins" row ("1 hr", "1 min" in the singular) under the time, with "Skipping next." in red above it while skipping (the tick calls `showEnabled` again when the skip ends, so note and button colour clear by themselves) (redrawn every second by
  a Handler tick from `onStart` to `onStop`; minutes round up like subtracting clock faces; "none"
  when Off or no day ticked; gray dashes while a typed time is unfinished), then a button row: On/Off (its label is the alarm's state; while Off the
  rest of the dialog is greyed out and inert via `setEnabledDeep`; tap toggles, and drops a skip), Del (asks first in a second
  Dialog, `confirm`, which `onStop` dismisses along with this one) and Close. Copies back only edited fields (`Alarm.update`), so a
  ring that happens while it is open isn't undone; time/day edits reschedule (dropping a snooze).
- **BootReceiver** — BOOT_COMPLETED / MY_PACKAGE_REPLACED -> `Alarm.restore` (alarms vanish on
  reboot and reinstall). MainActivity.onCreate calls it too.

## How a ring reaches the screen

- `MainActivity` already open: `AlarmService` uses the quiet deferred notification and calls
  `MainActivity.current.onAlarmChanged()` immediately (no overlay, no banner).
- Phone unlocked and in use (another app showing): `AlarmService` uses the quiet deferred notification
  (no heads-up banner) and `openOverOtherApps()` adds a 1-px `TYPE_APPLICATION_OVERLAY` window, then
  `startActivity` 300 ms later; allowed as `BAL_ALLOW_SAW_PERMISSION` (seen in logcat on the Pixel 9a,
  Android 17). Needs "Display over other apps" (`SYSTEM_ALERT_WINDOW` appop), granted by `./deploy`.
- Phone locked or asleep: `AlarmService` posts the `alarm` channel full-screen-intent notification to
  wake the screen and open `MainActivity` (`showWhenLocked` + `turnScreenOn`), then downgrades it to the
  quiet channel in `onActivityShown()` as soon as `MainActivity` resumes.

## It must never trap the user

An activity that occludes the keyguard blocks the normal lock screen: after a fingerprint unlock
you land back on it, and touch-to-unlock clears the keyguard before the activity even resumes, so
no "is it locked?" check catches that. So MainActivity finishes in `onStop()` unless ringing (the
screen going off or Home/Recents always stops it), after STOP, when the alarm stops another way, and
when it finds the keyguard locked with nothing ringing or snoozed. Don't add anything that keeps it
over the lock screen when no alarm rings, with ONE exception the user asked for, **snooze mode**:
SNOOZE does not finish (locked or unlocked), and `refresh()` keeps the snooze/stop screen up with
`FLAG_KEEP_SCREEN_ON` (including after fingerprint/PIN unlock) until the alarm rings again, STOP ends
the snooze and closes it, or Back / Home / Recents / screen-off stops it (`onStop` finishes it, while the
snooze keeps running: pressing power again shows the normal lock screen, and reopening the app returns
to the snooze/stop screen).

## Gotchas

- MainActivity (the only activity; EditDialog is a Dialog inside it) is locked to
  `screenOrientation="portrait"` in the manifest: the user wants the app vertical in every situation
  (it once opened in landscape from a phone lying on its side and stuck there). Don't add a second
  activity without the same attribute.
- Only alarms set in *this* app ring with these screens. Clock-app alarms show on the next-alarm
  line but ring with the Clock app's own screen: there is no API to take those over.
- No volume-key handling (the user removed it).
- Dead end, tried: finishing on `ACTION_USER_PRESENT` registered `RECEIVER_NOT_EXPORTED`. SystemUI
  (uid 10250, not the system uid) sends it, so a not-exported receiver never gets it.
  (`KeyguardManager.addKeyguardLockedStateListener` needs a signature permission.)
- `./deploy` grants over adb after each install: `POST_NOTIFICATIONS`, the `USE_FULL_SCREEN_INTENT`
  appop and the `SYSTEM_ALERT_WINDOW` appop. Without them the alarm rings but nothing takes over.
- `./deploy` puts the source hash into `versionName` and asks the phone for it (`dumpsys package`)
  to decide whether to install; `.built-hash` does the same for the build.
- The usbipd link into WSL stalls on transfers over a few hundred KB; the APK is small enough. The
  phone often drops off usbipd ("Shared", not "Attached"); `./deploy` re-attaches it.
- Testing a ring over the lock screen: make a temp alarm in the UI a couple of minutes ahead,
  `input keyevent KEYCODE_SLEEP`, wait, `screencap`. Dump the UI (`uiautomator`) before every tap and
  never tap blind: a dialog left open swallows the next tap (it once deleted the wrong alarm). To
  add or remove a test alarm while the phone is locked: `am force-stop` first (the running app caches the
  prefs and would write the old list back), edit `shared_prefs/alarms.xml` through `run-as`, then
  `am start` the app so `restore()` re-arms. Never keep a copy named `alarms.xml.bak` there: Android
  takes it for its own atomic-write backup and restores it over your edit when the prefs load.
- Testing on the phone without touching it: debug build, so `adb shell run-as com.hahnca.alarms cat
  shared_prefs/alarms.xml` reads the list; `uiautomator dump` gives button bounds for `input tap`.
- No time-zone-change hook: `at` is an absolute instant. After travelling, edit the alarms.
