# IShred 1.0.6

Offline Android data eraser by Jonathan Jackson. Android 10 / API 29 and later. Package: `com.jonjackson.ishred`; version code: `106`; target SDK: `35`.

IShred processes selected local files in place. It has no media vault, recovery-code store, internet permission, advertising, analytics, accounts or subscriptions. Settings, saved selection references and optional report metadata are encrypted locally. It never imports or retains original-file copies. Free-space overwriting creates temporary random data and removes its own working files afterwards.

## Build

The private recovery package includes the signing identity, Linux x86_64 build tools, Android platform and Java runtime. It does not need Android Studio, Gradle or internet access to build the APK.

On Linux x86_64 or a compatible Windows WSL Linux environment, extract the entire private recovery archive, open a terminal in `IShred`, and run:

```sh
python3 tools/build.py
python3 tools/test_core.py
```

The APK is written to `dist/IShred_<version>.apk`. Python 3 and a compatible Linux system are required; the tools are not Windows `.exe` binaries. If extraction drops executable permissions, run:

```sh
chmod +x toolchain/jdk/bin/* toolchain/sdk/build-tools/37.0.0/aapt2 toolchain/sdk/build-tools/37.0.0/zipalign
```

The smaller source-only archive excludes the signing secrets and binary toolchain. Set `ISHRED_TOOLCHAIN` to a compatible toolchain directory, or copy the supplied `toolchain` directory from your private recovery package. To preserve the update identity, also restore the original `private` directory. Never distribute that directory publicly.

For future updates, raise the manifest version code and version name and keep the signing key. The build, About screen, reports and release checks read the version from the manifest. `build.py` uses `private/IShred_Signing_Key.p12`, or `private/ishred-release.jks` (the same key) if the PKCS#12 file is not there; `private/signing-password.txt` holds the password.

## Source layout

- `MainActivity.java`: native screens, document selection, confirmation, locking, review tools and export.
- `Design.java`: vector icons, animated shield, surfaces and progress ring.
- `Storage.java`: local storage boundaries, identity checks and file-descriptor adapter.
- `EraseCore.java`: platform-independent overwrite and read-back engine.
- `Patterns.java`: explicit overwrite sequences and custom pattern parser.
- `EraseService.java`: foreground processing, cancellation, guard checks and reporting.
- `PrivateState.java`: AES-256-GCM settings and record storage, credential checking and report signing. Settings are in `metadata.enc`; each report, preset and unfinished selection is its own file in `records/`.
- `Reports.java`: report presentation and direct PDF export.
- `ReminderReceiver.java`: local weekly review notifications on a fixed weekly rhythm; never automatic deletion.
- Settings › More apps, Website, Privacy policy and Email open torusapps.com (or the email app) outside IShred, which never goes online.
- `Str.java`, `Words.java`: the text on screen in the phone's language or the one chosen in Settings, and the engine's own English turned into it. Text is in `res/values*/strings.xml`.
- `OpeningView.java`: the 2.5 s animated opening screen shown on a cold start.

## Tests

`tools/test_core.py` runs offline tests against synthetic buffers and disposable temporary files. It never targets user media.

`tools/test_android.py` is an optional Robolectric simulation suite: `AndroidTests` covers the app in general, `RepairTests` has a test for each fault repaired in 1.0.5 and `LanguageTests` checks that the language only changes what is shown. It requires Maven, test dependencies and the Android 10/15 Robolectric framework jars cached in `~/.m2`. These test-only dependencies are not inside the APK or offline build bundle. `ISHRED_MAVEN` can specify a Maven executable. The runner uses offline Maven mode; dependency installation is a separate development task.

Some Android POSIX operations are simulated using test-only Java file adapters because Robolectric does not implement those native operations completely. The test Keystore is an in-memory provider. These tests do not validate physical phone storage, OEM document providers or hardware-backed key protection.

## Storage limits

All eraser apps with equivalent Android permissions and storage access face the same flash and access limitations. Extra passes do not bypass wear levelling, remapped blocks, inaccessible flash areas or app-private storage. Read-back checks compare accessible bytes through the same file interface. They do not certify whole-device sanitisation or remove remote backups.

Copyright © Jonathan Jackson. Third-party build-tool notices are retained in the private recovery package. No Protectstar source code, assets, proprietary algorithm or certification is included.

## Error-review update

Version 1.0.1 corrects failure reporting, transactional settings/lock persistence, document-provider folder protection, read-only duplicate review, queued-job handling, completion UI/timing, contact-permission handling and long-path PDF wrapping. See `docs/history/IShred_1.0.1_Error_Review.md`. Android development-test dependencies can be downloaded explicitly with `python3 tools/test_android.py --online`; the installed app and APK build remain offline.

## 1.0.2

Version 1.0.2 fixes the weekly reminder being pushed back every time the app opened, version text fixed at 1.0.1, wrong tries not cleared by a biometric unlock, a missing erase notification on Android 13+, a contacts result shown over the lock screen, internal names in Settings and a duplicate protected folder. It adds Check for a newer version, More apps and Website under Settings › About, and the house-style bottom bar. See `docs/history/IShred_1.0.2_Error_Review.md`.

## 1.0.5

Version 1.0.5 repairs the 44 faults found in a full audit of 1.0.4. The most serious were a session that carried on through every file after overheating, photos from Android's Recent list that could not be erased, a way past a protected Documents folder on Android 10, and scans that found nothing when started at the top of internal storage. It also scrambles names before deleting, shows a finished notification and shows which duplicate stays. See `docs/IShred_1.0.5_Error_Review.md`.

## 1.0.6

Version 1.0.6 adds ten languages beside English: Simplified Chinese, German, Spanish, French, Italian, Portuguese (Brazil), Russian, Turkish, Hindi and Indonesian. IShred follows the phone, or a language can be picked in Settings › Language. The erasing itself has not changed. Reports, presets and exported JSON are saved in English whatever the language, so they open in any of them and older ones still read.
