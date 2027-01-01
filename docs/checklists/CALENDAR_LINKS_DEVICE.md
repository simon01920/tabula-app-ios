# CALENDAR_LINKS on the iPhone (manual; nothing below has run on a device yet)

Spec: docs/specs/CALENDAR_LINKS.md. Use a test calendar you control (e.g. an .ics file on your own HTTPS host or a calendar app's
public share link), never a classmate's link. Screenshot routes without network: `-TabulaScreen settings.school-connection`,
`-TabulaScreen calendar-link.guide`, `-TabulaScreen import.calendar-link`.

## Add a link
1. Import Timetable › Calendar Link › paste a link › Open Calendar. The preview shows **Keep Up to Date**, off.
2. Leave it off › Add as New: one-time import as before; Settings › School Connection still says "Add Calendar Link".
3. Again with the switch on: the connection preview appears (host under "From", lessons, exams, subjects, notices). A calendar with
   groups shows the Group picker; changing the group updates the counts.
4. Add as New Timetable: the sheet closes, the timetable is there; Settings › School Connection shows host, group, Last Updated.
5. Replace “…”: the alert names the timetable and the absences/grades that go; a `…-calendar-link.tabulabackup` appears in the
   backups folder (Settings › Backup).
6. In onboarding (no database yet) the switch is not offered.
7. Find Your University: search "palackeho", "warszawski", "ELTE", "karlova"; open a guide; Help Page opens Safari; empty search
   shows the system "No results" view.

## Refresh
8. Change the test calendar (add a lesson, move one, remove a future one) › Settings › pull down or Refresh Now: the change arrives;
   a past lesson you removed from the file stays.
9. Edit a lesson's room in Tabula, refresh without a change at the source: your room stays.
10. Serve the same file again: refresh is quick (304 if your host sends ETag/Last-Modified); Last Updated moves.
11. Cut the file to less than half of its lessons: the alert "Apply the new calendar?" with Apply Anyway / Not Now; Not Now changes
    nothing.
12. Make the link return 404: "The link no longer works…"; lessons stay; Replace Link… with a working link brings updates back
    without duplicate lessons.
13. Flight mode, Refresh Now three times: "could not be loaded", then "Automatic updates are paused…".
14. Close the app, wait over 6 hours, open it: a refresh runs by itself (Last Updated changes). Leave the phone locked overnight:
    nothing breaks; background refresh is not promised.

## Remove
15. Remove Connection… › Keep Lessons: lessons stay, row says "Add Calendar Link".
16. Again with a new connection › Delete Lessons: lessons, exams and subjects from the link go; a lesson or homework you added stays;
    the calendar-link backup made before Replace stays. Works in flight mode. Make Delete fail (read-only store): the error shows and
    the connection stays. Last weeks' lessons go too; one with your note or bring list stays only in the past weeks. Connect the
    same link again: the lessons are back.
17. Delete the app, install again: School Connection is empty (the Keychain item was removed at launch).

## Every screen (preview, connection preview, guide list, guide detail, School Connection, Remove dialog, alert)
- States: empty (no connection), normal, long host and long university names, a problem row.
- Dynamic Type XXL and AX5: nothing clipped; the bottom buttons stay reachable.
- Dark mode; Reduce Motion (no custom animation here); German and Hungarian (long strings); Japanese and Chinese.
- VoiceOver: the switch reads its state; the step numbers are read before each step; the host row reads "From, host".
- The link itself is never shown, only the host; it is not in the clipboard after the import.

## Review fixes (2026-12-31)
- Not Now, then close and reopen the app at once: no question; after 6 hours it is asked again.
- Open any sheet (e.g. an editor), go to the home screen, change the test file to far fewer lessons, wait 6 h (or set the clock), come back:
  the question appears above the sheet.
- Change the device time zone after connecting, refresh: lesson times do not move.
- Replace Link with a broken link: the error shows in the sheet, the old link keeps working.
- VoiceOver on a guide step reads "Step 1: …".

## Reinstall and two devices (2027-01-01)
- **Reinstall:** connect a link, add a note to a lesson and mark one absence; delete the app, install again, restore the database
  (iCloud or a backup), add the same link with Keep Up to Date: no lesson appears twice, the note and the absence are still there.
- **Two devices:** iPhone and iPad with iCloud sync, the same link on both. Edit a lesson's room on the iPhone, refresh on the iPad, then
  change the test calendar and refresh on both: no doubled lesson, the user's room stays, the change arrives once (RISKS #131).
- **Busy taps:** start Refresh Now on a slow link and tap Remove Connection at once: it finishes immediately (also in flight mode); Apply
  Anyway during a refresh runs after it, with a message if it cannot.
- **Leaving mid-refresh:** pull to refresh and go to the home screen at once: no "could not be loaded", the failure count does not grow.
- **iPad:** the footer and privacy texts say "this device".
