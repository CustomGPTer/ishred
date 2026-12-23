# IShred 1.0.5 — validation

Date: 23/12/2026. Package `com.jonjackson.ishred`, version 1.0.5, version code 105. Minimum Android 10/API 29; target API 35.

| Check | Result |
| --- | --- |
| Core engine/parser | 4,057 assertions passed (`tools/test_core.py`). New: the whole pass is written and flushed before it is read back, every byte of every pass is read back, and one wrong byte is caught wherever it is |
| Android simulation | 193 tests passed; zero failures, errors or skips; API 29 and API 35 (`tools/test_android.py`). 86 are the 1.0.4 suite and 107 are new in `RepairTests`, covering each repair that can be simulated |
| Android 10 emulator | Repairs B02, B03, B07, B08, B09, B14, B17, B18, B19, B42, B43 and B44 checked with the installed app, along with name scrambling, the finished notification and an update from 1.0.4 with a lock, preset, protected folder and reports |
| Android 14 emulator | The same update, name scrambling, notifications, dialogs, long press, display changes and an ended free-space run |
| Static release checks | Compiled package/version/minimum SDK, no internet permission, original signing identity, Android 10 signature verification, ZIP integrity/alignment, SHA-256 and no signing secrets in APK passed (`tools/verify_release.py`) |

APK `IShred.apk` (built as `dist/IShred_1.0.5.apk`): 131,623 bytes, SHA-256 `205c5642c6c7879c6dd7607a80a00eef03ea6b8dae10868442abaae31934d16f`.

Original signing certificate SHA-256: `01dfd450807f79dd0a9f4679767f3db868d3ed3abe34132a608cea8c62a31cad`.

## Still to check on a phone

The emulators have no fingerprint reader, no real heat and no maker's changes to Android. Biometric unlock, a real overheating stop, a real USB drive, PDF export in other apps and file pickers from phone makers remain phone checks. No real user media was erased in any test.

Earlier results are in `history/`.
