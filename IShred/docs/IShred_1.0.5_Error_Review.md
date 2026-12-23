# IShred 1.0.5 — error review and fixes

23/12/2026. Version **1.0.5**, version code **105**. Same package, same signing key and same encrypted settings, so 1.0.5 installs over any earlier version and keeps settings, app lock, protected folders, presets and reports.

A full audit of 1.0.4 listed 44 faults: 4 high, 15 medium and 25 low. Each was reproduced against the unchanged 1.0.4 code before anything was altered, either on Android 10, in the Android simulator or by reading files where nothing runs (B40, B41). All 44 are repaired.

## High

| No. | Fault in 1.0.4 | Repair in 1.0.5 |
| --- | --- | --- |
| B01 | Overheating or a low battery stopped only the current file. The session went on to the next one, and the next, leaving each half overwritten. | These now end the session. Remaining files are not touched, and the report says how many are left. |
| B02 | Files picked from Recent, Images, Videos, Audio or Documents could not be overwritten on Android 10 to 12, because Android opens those lists for reading only. | With storage access on, a picked file is erased through its own path. Without it, IShred says why at once and offers storage access. Delete only still works on them. |
| B03 | On Android 10, a file in a protected Documents folder could be erased when picked, because Android names that folder in a second way. | Both names lead to the same folder. A location that cannot be checked is refused while any folder is protected. |
| B04 | Find duplicates and Review large files found nothing when started at the top of internal storage, and showed a blank result. | The top of internal storage can be scanned. Results explain what was skipped, and an empty result says so. |

## Medium

| No. | Fault in 1.0.4 | Repair in 1.0.5 |
| --- | --- | --- |
| B05 | Folders of more than 5,000 items were cut short without a word. | Every item is listed. The first 300 are drawn, with a count of the rest, and search covers them all. |
| B06 | "Select visible files" took files that were not on screen, took protected files too, and could freeze the app. | It is now "Select all N matching files", leaves protected files out and says how many. |
| B07 | Dark mode, a display setting or low memory lost the selection, the screen and the method. | The app redraws in place for those changes. If Android ends it in the background, the selection comes back from an encrypted file that is removed at the next ordinary start. |
| B08 | Tapping a notification opened another copy of the app on Home. | It opens the running copy on the progress screen. |
| B09 | "Hide screenshots & app previews" did not cover dialogs, where file names and reports appear. | Every dialog is covered. |
| B10 | The review never showed what was inside a chosen folder, or that a filter had been on. | "Show every file" lists the whole job. Notes cover filters, hidden files and what happens to folders. |
| B11 | A preset holding a folder worked once, because the emptied folder is deleted too. | Folders are still deleted once empty, and the review says so. A preset loads whatever is still there and says what was left out. |
| B12 | "Camera files" hid videos. | It shows photos and videos, and the browser says when a filter is on. |
| B13 | Read-back compared each block straight after writing it, from memory, with a flush for every block. | Each pass is written and flushed once, then the whole file is read again and compared by SHA-256. Android gives apps no way to empty its memory cache, so small files may still be answered from memory. The app and SECURITY.md say so. |
| B14 | A free-space overwrite that Android ended left its data on the phone and did not mention it. | The next start removes it, says how much was recovered and records an "Interrupted" report. |
| B15 | Delete only reported bytes as written, and folders were counted as files. | Bytes written, folders removed, files completed and names scrambled are counted separately. |
| B16 | Every settings change rewrote all saved reports on the main thread. | Each report and preset has its own encrypted file. Existing ones are moved at the first start. Reports are opened and checked in the background. |
| B17 | A keyboard, Switch Access or Voice Access could not confirm an erase. | A long press works for them. The tick, and the typed word for big jobs, are still needed. |
| B18 | A protected folder typed with other capitals protected nothing. | Protection ignores capitals, as Android's storage does. "Protect" in the file browser avoids typing. |
| B19 | On memory cards and USB drives, files could be refused as changed, because their file numbers are not permanent. | Those files are checked by path, size and date instead. |

## Low

| No. | Fault in 1.0.4 | Repair in 1.0.5 |
| --- | --- | --- |
| B20 | The selected count in the browser did not change as files were ticked. | It does. |
| B21 | One unreadable folder or changing file ended a whole scan. | It is skipped and counted. |
| B22 | "About results" closed the results. | They stay open. |
| B23 | A file chosen in the browser and in the picker was processed twice. | It is processed once. |
| B24 | Changing the phone's clock skipped the wait after wrong PINs, or stretched it to a year. | The wait runs on the phone's timer. A restart begins it again. |
| B25 | The app lock could be removed or changed without the PIN. | The current PIN or password is asked for. |
| B26 | With the app lock on, picker errors were never shown. | They wait until IShred is unlocked. |
| B27 | Large text was cut off in the bottom bar. | The bar grows, and its labels shrink just enough to fit. |
| B28 | Some controls were too small, unnamed or silent to a screen reader. | All are at least 48 dp, named and marked as buttons. Progress is read out. |
| B29 | The Animations setting did not cover the opening, and the shield kept moving in the background. | Both follow it. |
| B30 | Switching the reminder off asked for notification permission. Refusing left a reminder that could never appear. | It asks only when switched on. If refused, the switch goes back off and says why. |
| B31 | Back went to Home from sub-pages, and changing a setting jumped to the top. | Back returns to the screen before. The place on the page is kept. |
| B32 | Rotating the welcome screen skipped it for good. | It stays until answered. |
| B33 | Several actions gave no message, or the wrong one. | Busy, preparing, loading and missing-folder messages were added. |
| B34 | Compact list changed almost nothing. | It makes rows and cards smaller on every screen. |
| B35 | Thumbnails switched on hidden files, and a preset changed the usual read-back choice. | Neither changes a setting. |
| B36 | Ordinary folders with "/Android/data" anywhere in the path were refused. | Only the real Android folder on each storage is reserved. |
| B37 | Access to picked files was never given back. | It is given back when no selection, preset or running session needs it. |
| B38 | Unlocking waited behind picture previews. | PIN checks and previews each have their own queue. |
| B39 | If a report could not be saved, the next start said that Android had interrupted the session. | The running marker is cleared separately from the report. |
| B40 | The release check did not start by itself. | The release workflow starts it. |
| B41 | Old values, an unused constant, an unneeded permission on Android 11 and 12, and old test results. | Removed or brought up to date. |
| B42 | A contact was deleted by a number that can move to another person, or to two people joined by a sync. | The stored records behind each contact are checked first. A contact that changed is left alone and counted. |
| B43 | With storage completely full, nothing could be erased. | Erasing carries on, and the report says that no running record was kept. |
| B44 | A passing key store fault told the user to clear the app's data. | IShred tries three times, then offers "Try again" and explains that the settings are still saved. Nothing can be erased until they open. |

## Added

- **Scrambled names.** Before an item is deleted it is renamed to random letters, three times where IShred can use its path and once through Android's picker. If Android refuses, the item is deleted as before.
- **Finished notification.** It says how a session ended, without file names, unless the progress screen is open.
- **Which duplicate stays.** Each duplicate shows the copy that is not offered for erasing.
- **Torus tag,** so that Torus Apps shows IShred as installed.

## Found while testing the repairs

- After updating from 1.0.4, Android could go on using the old version's notification link, so B08 would have remained until the phone was restarted. The links now have new numbers.
- Protecting a folder from the browser could make Back go round in a circle. Back now always reaches Home.
- Two screens starting together could have moved the old reports twice. Only one move runs at a time.

## Left as designed

- Folders chosen through Android's picker are emptied but kept, so that nothing unreviewed is deleted with them.
- Reminders stop after a phone restart until IShred is opened. IShred has no start-at-boot permission.
