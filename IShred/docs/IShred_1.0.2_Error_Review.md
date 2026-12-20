# IShred 1.0.2 — error review and fixes

Reviewed for Jon Jackson on 26/11/2026, starting from the IShred 1.0.1 private recovery package (Drive APK's › IShred). Corrections and additions are in version **1.0.2**, version code **102**. Same package, same signing key and same encrypted settings format, so 1.0.2 installs over 1.0.0 or 1.0.1 and keeps settings, presets and reports.

## Errors found and fixed

| Finding | Effect in 1.0.1 | Fix in 1.0.2 |
| --- | --- | --- |
| Weekly reminder restarted on every launch | Each time IShred opened, the reminder alarm was cancelled and set again for seven days from that moment. Anyone who opened IShred at least once a week never got the reminder. | The reminder keeps the weekly rhythm that started when it was switched on. Opening the app re-sets the same next time instead of pushing it back. Switching it off and on starts a new rhythm. |
| Version typed into the code | About, the operation record footer and the report's `appVersion` were fixed text "1.0.1", so any later build would show and record the wrong version. | Version is read from the installed app. A report's footer shows the version that made that report. |
| Biometric unlock left wrong tries counting | A biometric unlock did not clear earlier wrong PIN/password tries, so one more wrong try later could start a 30-second or longer lock-out. | A biometric unlock clears the count, the same as a correct PIN or password. |
| Erase notification could be missing on Android 13+ | The notification permission was only asked for when switching on reminders. Without it, the progress notification and its Stop button did not appear during an erase, although the screens say processing continues "with an Android foreground notification". | IShred asks for notification permission when an erase starts, if it has not been given. Erasing still works if it is refused. |
| Contacts result shown over the lock screen | If IShred locked while contacts were being deleted, the result ("N contact records removed") appeared over the lock screen. | The result waits until IShred is unlocked. |
| Settings showed internal names | Colour theme showed "dark"/"amoled"/"system" and Screen layout showed "cards"/"compact"; choice lists did not mark the current setting; Automatic lock showed "300 seconds". | Settings show the same names as the choices ("AMOLED black", "Compact list", "5 minutes after leaving IShred") and each list marks the current choice. |
| "Checking…" never showed on the lock screen | The Unlock button was meant to read "Checking…" while the PIN is checked (about a second with 600,000 PBKDF2 rounds), but the screen was not redrawn. | The lock screen redraws while checking and after a wrong try. |
| Same folder could be protected twice | Protect a folder added duplicate entries. | A folder already in the list is not added again. |

## Added

| Addition | Detail |
| --- | --- |
| More apps | Settings › About › More apps lists the developer's other 71 apps by group with their icons. Each opens its website in the browser; the last button opens the apps hub. Generated from the Site tools app list. |
| Check for a newer version | Settings › About. IShred never goes online, so this opens the releases page (customgpter.github.io/ishred/releases.html) in the browser, with a reminder to install over the old version rather than uninstalling. |
| Website | Settings › About › Website opens customgpter.github.io/ishred. |
| About | "Developed by Jonathan Jackson ©" and the real version number. |
| Bottom bar | House style: full-width bar, solid background, icon over label, selected tab shown by a pill behind the icon (it was behind icon and label). |

IShred still has no internet permission. Links open in the phone's own browser.

## Checked and left as designed

- Reminders still stop after a phone restart until IShred is opened again. The original build deliberately has no start-at-boot permission (its release check forbids `RECEIVE_BOOT_COMPLETED`), and the Settings text already says so.
- Picking files through Android's picker with "Lock immediately" on returns to the lock screen. That is the chosen lock timing; the selection is kept.
- Document-picker folders are kept after their contents are erased, by design, to avoid recursive deletes of unreviewed files.

## Verification

- **Core engine:** 2,227 assertions passed (unchanged suite).
- **Android simulation:** 86 tests passed, no failures, errors or skips, on Android 10 (API 29) and Android 15 (API 35). 1.0.1 had 75; the new ones cover the reminder rhythm, readable settings and the About section, the More apps list and icons, the report footer version, and the website screen renders.
- **Release checks:** package `com.jonjackson.ishred`, version 1.0.2 (102), minimum Android 10, no internet permission, original signing certificate `01dfd450…1cad`, Android 10 signature verification, alignment and no signing secrets in the APK all passed.
- **APK:** IShred.apk, 371,084 bytes, SHA-256 `bf151ada3399a44663c4ef1b51c8579fbd81ace42b77e0869f7ef001ca3a20f1`.

Robolectric is a simulation. Real phone checks from the handover still apply, especially the new links (they need a browser on the phone).
