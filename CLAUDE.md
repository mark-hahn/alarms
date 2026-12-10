# alarms

Android alarm app: a list of alarms (name, 24-hour time, weekdays), each edited live in a pop-up.
A ringing or snoozed alarm shows the snooze/stop screen (4 equal 25% rows: clock, alarm name,
snooze countdown, side-by-side SNOOZE / STOP) on top whether locked or unlocked, screen on; while
ringing, tapping anywhere outside STOP snoozes; while snoozing, SNOOZE restarts the timer, STOP ends
the snooze and closes the app, Home / screen-off closes the screen while keeping the snooze running
(reopening the app returns to the snooze/stop screen; only one alarm can be snoozed), and Back does
nothing. Otherwise it is a normal app and never sits over the lock screen. Plain Java, no AndroidX.
Architecture note: `.claude/architecture.md`.

## Rules

- The user's vision is limited: keep text huge and high contrast, buttons large.
- After each app change, install it with `./deploy` (the phone is on usb): the user tests on the phone
  and expects to see the change there without pressing Run. Check scripts with `bash -n run deploy`.
- The user may be using the phone while you test it over adb: keep adb taps short, and put back
  anything a test changes (alarm names, times, days).

## Facts

- Git: branch `main`, remote `origin` = public GitHub repo `mark-hahn/alarms` (ssh). The user makes the
  commits and pushes.
- App label `Alarms`, package `com.hahnca.alarms`, minSdk 34, built locally on this WSL box (SDK at `/root/Android/sdk`).
- `./run` -> `./deploy`: builds the APK, installs it on the phone on adb, grants the notification,
  full-screen and "display over other apps" permissions. Several phones on adb: `./deploy <serial>`.
- Over wifi ("all 3 phones" = Pixel 9a, 7a, 6a): from this laptop, scan 192.168.1.1-254 for port 5555,
  `adb connect <ip>:5555`, match `ro.serialno` (serials and gotchas: "Phone APK over wifi, no cable" in
  `/root/apps/tv/.claude/architecture.md`), `./deploy <ip>:5555`, then `adb disconnect`. A phone that
  isn't found has adb off tcp (rebooted): on the cable, `adb -s <serial> tcpip 5555`. Never uninstall on a
  signature mismatch: that wipes its alarms.
