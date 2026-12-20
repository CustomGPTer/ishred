# IShred 1.0.1 — validation

Date: 25/11/2026. Package `com.jonjackson.ishred`, version code 101. Minimum Android 10/API 29; target API 35.

| Check | Result |
| --- | --- |
| Core engine/parser | 2,227 assertions passed, including exact short-write accounting and verification/cancellation failures |
| Baseline reproduction | The new verification-failure byte-count regression fails against original 1.0.0 source, confirming the issue |
| Android simulation | 75 tests passed; zero failures, errors or skips; API 29 and API 35 |
| Metadata/lock persistence | Write failures, silently discarded AtomicFile writes, rollback, atomic lock settings and JSON alias isolation checked |
| Storage protection | Unresolved documents blocked when protected folders exist; resolved media aliases checked; traversal and symlinks rejected |
| Review access | Duplicate-review descriptors opened read-only; write calls refused |
| Workflow/UI | Frozen monotonic timer, completion-state race, zero-byte completion display, interrupted notice after unlock, partial permissions and cancelled holds checked |
| Report handling | Signature/tamper checks, bounded history and oversized signed summaries checked |
| PDF checks | Long-token wrapping measured with native graphics; API page/write/close flow checked with a recording shadow, not a native PDF backend |
| APK checks | Compiled package/version/minimum SDK, no internet permission, original signing identity, Android 10 signature verification, ZIP integrity/alignment, SHA-256 and no signing secrets in APK passed |
| Recovery | Archive extracted to a clean directory; rebuilt offline using only its bundled toolchain and original signing key; core/static checks passed |
| Payload comparison | classes.dex, AndroidManifest.xml and resources.arsc match the delivered APK payload byte-for-byte |

APK SHA-256: `bba0f6665b936ce14298f5d05e3b7defbb0f149b4b34c262e5ec6bce63c9d011`.

Original signing certificate SHA-256: `01dfd450807f79dd0a9f4679767f3db868d3ed3abe34132a608cea8c62a31cad`.

The core assertion count includes repeated monotonic progress checks and is not a count of independent features. Android tests use Robolectric, a test-only memory Keystore, and selected simulated POSIX file operations on disposable files. No real user media was erased. No physical Samsung phone or Android emulator was connected. Real provider behaviour, hardware Keystore/biometrics, SD/USB, native PDF exports, thermal and foreground-service behaviour remain device checks.

See `IShred_1.0.1_Error_Review.md` for corrected findings and the handover for disposable-file phone checks. This build uses the original package/key and encrypted metadata format for an install-over update. Do not uninstall merely to update, since uninstalling removes local app settings/reports.

All eraser apps with equivalent Android and storage access face the same flash/private-storage restrictions. These checks do not provide independent certification or an error-free guarantee.
