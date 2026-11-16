# Cave mode

Cave mode is the underground half of the app. It runs over the lock screen so the phone never
needs unlocking during a trip, while everything else on the phone stays locked.

## Entering

`LibraryScreen` → **Enter cave mode** opens `CaveChecklistScreen` for the current folder, which
becomes the *trip folder*. The checklist shows:

| Item | Check |
|---|---|
| Trip folder | Number of files stored under it (warns when empty) |
| Permissions | Calls, SMS, phone state, contacts, notifications. **Grant** requests them all |
| Aeroplane mode | Live, from `RadioStatus.airplaneMode()`; button opens the system setting |
| Screen auto-off | Device-admin permission and idle time (see below) |
| Lock screen | Manual tick: the notification appears on the lock screen and the Aeroplane tile works there. Includes the Samsung settings that commonly block this |

None of the items block starting. **Start cave mode** calls `Prefs.startCave(rel)`, which records
the trip folder and start time and sets `active = true`, then launches `CaveModeActivity` and
finishes `MainActivity`.

## Running over the lock screen

`CaveModeActivity` has `android:showWhenLocked="true"` in the manifest and also calls
`setShowWhenLocked(true)`. As a result:

- Pressing power wakes the phone straight into the app, without unlocking.
- Home, Recents or other apps require the normal unlock.
- The screen timeout is the system's. There's no `FLAG_KEEP_SCREEN_ON` and no wake lock, and
  brightness is always the system brightness.

### Screen auto-off

Android gives a show-when-locked app the phone's full screen timeout, whereas the normal lock
screen turns off after about 10 s. Without help, an accidental wake in a pocket would keep cave
mode lit for the whole timeout (10 minutes on the test phone).

With the **device admin** permission (granted from the checklist, *Screen auto-off → Allow*),
`CaveModeActivity` turns the screen off itself with `DevicePolicyManager.lockNow()`:

| Situation | Screen turns off after |
|---|---|
| Woken, never touched | 15 s (`ScreenOff.WAKE_SECONDS`) |
| After the last touch | the chosen time: 30 s, 1 min (default) or 2 min; or never |
| Touched, but nothing happening (taps in a pocket) | 1 min after the last real use (`ScreenOff.AIMLESS_SECONDS`) |
| Typing | counts as use: the note editor and Call & SMS fields report each change |

- "Real use" means a finger moving more than a short distance (scroll, pan), a second finger 
  (pinch), moving to another screen, or typing. Movement is spotted once for the whole window in 
  `dispatchTouchEvent`; navigation and typing are reported through `LocalUserActivity`.
- Touches are detected with `Activity.onUserInteraction()`. The timer only runs while the activity
  is resumed (screen on, app in front), so it costs nothing otherwise.
- The admin uses only the `force-lock` policy (`res/xml/device_admin.xml`).
- Side effects: after `lockNow()`, Android asks for the PIN or pattern rather than a fingerprint
  for the next full unlock. An active device-admin app can't be uninstalled until it's turned off
  in *Settings > Security > Device admin apps*. Updating with `adb install -r` works as normal.
- Tested on the phone: untouched, the screen went off after 15 s; after one touch, 61 s.

### Getting back in: the notification

If the user leaves the app while locked (Home, swipe away), a `showWhenLocked` activity can't
be relaunched from the launcher without unlocking. `CaveNotification` solves this:

- It's posted when cave mode starts: ongoing, silent, `VISIBILITY_PUBLIC`, low importance.
- Its `contentIntent` opens `CaveModeActivity`, which shows over the keyguard, so tapping it on
  the lock screen goes straight back in.
- Android 14+ lets users swipe away even ongoing notifications. The `deleteIntent` fires
  `CaveNotificationReceiver`, which re-posts it if cave mode is still active.
- There's no service behind it. A static notification costs nothing.

This needs notification permission (Android 13+) and lock-screen notifications enabled in the
system settings, which is why both are on the checklist.

## Screens

The bottom bar has four items:

| Item | Action |
|---|---|
| **Trip** | Back to the trip folder, clearing the back stack |
| **Trip notes** | Opens this trip's single note file, creating it on first use |
| **Call/SMS** | See [calls-and-sms.md](calls-and-sms.md) |
| **Exit** | Confirm dialog, then the exit flow below |

### Browsing (`CaveBrowse`)

- Opens at the trip folder, labelled "Trip folder". The **Up** arrow goes to the parent folder
  all the way to the library root, so the **whole library** is reachable, not only the trip
  folder. Up pops the back stack when the previous entry is the parent; otherwise it navigates
  there.
- The folder list is read-only (`editable = false`).
- A banner warns when aeroplane mode is off.

### Favourites

- **Long-press** a file in the list, or tap the **star** in the viewer, to toggle it.
- Favourites are stored as library-relative paths in `Prefs.favourites`.
- At the trip folder and the library root, every favourite is pinned in a "Favourites" section
  above "All files". The list waits for favourites to load before showing, and scrolls back to
  the top when they change, so they're never hidden off-screen.
- Renaming, moving or deleting in normal mode updates favourites (`Prefs.pathChanged`). Changes
  made from the desktop manager don't; such stale favourites are simply not shown.

### Trip notes

`LibraryRepository.tripNote(tripFolder, tripStartedAt)` returns
`Trip notes yyyy-MM-dd HHmm.md` in the trip folder. The name comes from the trip's *start*
time, so every press of **Trip notes** during one trip opens the same file. The editor autosaves
(see [library-and-viewers.md](library-and-viewers.md#notes)).

## Exiting

1. **Exit** → confirm.
2. `requestExit()` calls `KeyguardManager.requestDismissKeyguard`, so the system asks for the
   PIN, pattern or fingerprint. A found or borrowed phone can't leave cave mode.
3. On success, `exitCaveMode()`:
   - `Prefs.endCave()` copies the trip into `lastTrip` and clears `active`
   - cancels the notification
   - opens `MainActivity` with `EXTRA_SHOW_SUMMARY`

`TripSummaryScreen` shows the duration, a reminder if aeroplane mode is still on, and every note
or text file in the trip folder modified during the trip. **Done** opens the trip folder with
its parents on the back stack. The last summary is also available from the library menu.

## Battery measures

| Measure | Where |
|---|---|
| Pure black theme (OLED pixels off) | `ui/theme/Theme.kt` |
| No navigation animations | `CaveNav` NavHost transitions = `None` |
| No services, alarms, jobs, location, sensors | whole app |
| Radio listeners only while needed | Call/SMS screen open, or SMS queued (see [calls-and-sms.md](calls-and-sms.md)) |
| Bitmaps sized to the screen, not the source | viewers / deep zoom |
