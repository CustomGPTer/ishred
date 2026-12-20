# IShred 1.0.2 — validation

Date: 26/11/2026. Package `com.jonjackson.ishred`, version 1.0.2, version code 102. Minimum Android 10/API 29; target API 35.

| Check | Result |
| --- | --- |
| Core engine/parser | 2,227 assertions passed (`tools/test_core.py`) |
| Android simulation | 86 tests passed; zero failures, errors or skips; API 29 and API 35 (`tools/test_android.py`) |
| New in 1.0.2 | Weekly reminder rhythm (reopening keeps the next time; switching on starts a new rhythm), readable Settings names and current choice, About section and version from the package, More apps list and icons (every group has an icon per app, IShred not listed), report footer version |
| Static release checks | Compiled package/version/minimum SDK, no internet permission, original signing identity, Android 10 signature verification, ZIP integrity/alignment, SHA-256 and no signing secrets in APK passed (`tools/verify_release.py`) |
| Signing key | The JKS copy `ishred-release.jks` signs with the same certificate as the original PKCS#12 key |

APK `IShred.apk` (built as `dist/IShred_1.0.2.apk`): 371,084 bytes, SHA-256 `bf151ada3399a44663c4ef1b51c8579fbd81ace42b77e0869f7ef001ca3a20f1`.

Original signing certificate SHA-256: `01dfd450807f79dd0a9f4679767f3db868d3ed3abe34132a608cea8c62a31cad`.

Android tests use Robolectric, a test-only memory Keystore, and selected simulated POSIX file operations on disposable files. No real user media was erased. Real provider behaviour, hardware Keystore/biometrics, SD/USB, native PDF exports, browser links, thermal and foreground-service behaviour remain phone checks. The 1.0.1 results are in `history/VALIDATION_1.0.1.md`.
