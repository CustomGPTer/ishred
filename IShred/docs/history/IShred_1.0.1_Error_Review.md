# IShred 1.0.1 — error review and fixes

Reviewed for Jon Jackson on 25/11/2026. This review used the saved original IShred 1.0.0 private recovery package. Corrections are included in version **1.0.1**, version code **101**.

The review found real application errors beyond the initial test coverage. The new verification-failure regression was also run against the original 1.0.0 engine and failed as expected; the corrected engine passes it. Findings below describe the original behaviour and the delivered correction.

| Finding | Original effect | Correction and coverage |
| --- | --- | --- |
| Written-byte undercount after an error | Progress was recorded only after a whole chunk had been verified. A failed read-back, short-write failure or cancellation could leave overwritten bytes missing from the report. | Record every confirmed positive write before flushing/verifying. Regression checks cover mismatches, partial-buffer failures and cancellation during reading. Verification failure leaves the file present and never falls back to deletion. |
| Inconsistent settings after a failed save | The live JSON object was changed before persistence completed. A storage failure could leave the displayed/in-memory setting different from its saved value. | Clone, persist, verify the encrypted envelope, then commit the live state. Injected write failures and an AtomicFile implementation that silently discards a write are rejected. |
| Split app-lock updates | Enabling/disabling the lock wrote related fields separately. Failure partway through could leave a partially updated lock configuration. | Credential, enablement and retry-counter changes commit together. Failed enable/disable operations preserve the previous configuration. Password derivation runs outside the store monitor. |
| Mutable JSON aliasing | Objects supplied by callers could remain shared with the live store, allowing later changes without a corresponding save. | Deep-copy JSON values before committing; tests mutate caller-owned objects/arrays and confirm saved state stays intact. |
| Protected-folder gaps through document aliases | Some Android media/document selections could not be resolved to a path, so custom path protection might not be enforced through that route. | Resolve local media aliases when possible. When custom protected folders exist, a document whose path cannot be checked is blocked. Use shared-storage browsing for that selection. Alias and unresolved-path regressions pass. |
| Duplicate review requested write access | Duplicate hashing used the same read/write descriptor adapter as erasing, causing unnecessary failures on read-only files. | Explicit read-only descriptors for review; the adapter itself refuses writes in that mode. |
| Session timer and completion controls | The timer continued increasing after completion and used wall-clock time. A timing race could leave the Stop button visible if the status text had already changed before the running flag changed. Zero-byte successful jobs could show 0%. | Use monotonic elapsed time, freeze it at completion, track the busy-state transition independently of status text and show completed progress for successful zero-byte jobs. |
| Background and confirmation handling | A completed background review could produce a stale dialog. Interrupted-session details could appear over the lock screen. A second pointer did not explicitly cancel the hold gesture. | Discard stale/background review results, defer interruption details until unlock, acknowledge that notice, cancel holds on extra pointer events and cancel pending holds when leaving the app. |
| Queued jobs, cleanup and service teardown | A queued operation could momentarily look finished or show an older result. Temporary cleanup checked only the running flag. Service teardown could set the global cancellation flag while idle. | Treat queued jobs as busy, clear the old result when staging, serialize cleanup against staged/running work, finish service state on the main thread and restrict destruction cancellation to an owned active worker. |
| Partial contacts permission grant | Granting the first permission while denying the second could lead back into the permission request flow. | Check both permissions and explain a partial refusal without automatically requesting them again. |
| Long report paths and history growth | A long filename/path without spaces could run off the PDF page. Retaining up to 100 unrestricted reports could make encrypted metadata unnecessarily large. | Split long tokens using actual text measurements. Bound retained report history to 8 MiB. Oversized per-item details become a signed history summary; the complete latest report remains exportable from the session screen before starting another session or closing IShred. |
| Repeated platform calls and checkpoints | Battery/thermal queries ran for every small I/O operation and metadata checkpoints were written after every item. | Keep per-buffer cancellation checks, limit health queries to once per second and rate-limit intermediate checkpoints while retaining an end-of-batch checkpoint. |

## Verification

- **75 Android simulation tests passed**, with zero failures, errors or skips, across Android 10/API 29 and Android 15/API 35.
- **2,227 core assertions passed**, including exact write counts, partial writes, failed verification, cancellation, pattern parsing and a disposable-file overwrite. The assertion count includes repeated progress monotonicity checks; it is not a count of independent features or devices.
- The new failure-count regression fails on the original 1.0.0 engine and passes on the corrected engine.
- Static release checks inspect the compiled package ID, version/minimum SDK, permissions, signing identity, ZIP contents, alignment and SHA-256.
- The corrected APK retains package `com.jonjackson.ishred` and the original signing identity. It is intended to install over 1.0.0 without uninstalling.
- The recovery-package rebuild result is recorded in `VALIDATION.md` and `Recovery_Rebuild_Verification.txt`.

No real user media was erased during testing. Tests used synthetic buffers, disposable temporary files and simulated Android providers.

## Practical limits of these checks

Robolectric is an Android simulation. Its test Keystore is an in-memory provider, and selected POSIX tests use disposable Java-file operations because the simulator does not fully implement Android native file operations. PDF text wrapping is checked with native graphics; PDF page creation/write/close orchestration uses a recording API shadow because this simulator has no native PdfDocument backend. That test does **not** validate a real exported PDF's format or rendering.

Physical Samsung testing remains necessary for actual file-provider behaviour, hardware Keystore/biometrics, SD/USB storage, PDF exports, thermal behaviour and foreground-service limits. Start with disposable files and follow the handover checks. These results do not justify an “error-free” or independently certified claim.

All eraser apps with equivalent Android permissions and storage access face the same flash wear-levelling, inaccessible-storage and private-app-data restrictions. The app continues to explain those shared limits. Additional overwrite passes do not grant access to hidden flash areas or remote copies.
