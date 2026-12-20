# IShred security

This page explains what IShred does to your files and how it protects its own records, in plain terms, with pointers to the code so anyone can check it.

## What IShred does

- **Overwrites before deleting.** The files you choose are overwritten in place with the method you pick (single pass, several named patterns or your own), then deleted (`EraseCore.java`, `Patterns.java`).
- **Checks its work.** Optional read-back checks confirm the overwrite reached the file before it is removed (`EraseCore.java`).
- **Free-space overwrite.** It can fill free space with random data in its own folder and then remove that data again, to make earlier deletions harder to recover (`EraseService.java`).

Flash storage moves data around internally, so no app can promise every old copy is gone. IShred says so in the app and does not claim certification.

## What IShred keeps

- Its settings, the app lock check value, saved presets and session reports are kept in one small file in its private storage, encrypted with AES-256-GCM using a key held in Android Keystore (`PrivateState.java`).
- The app lock password is checked with PBKDF2-HMAC-SHA256 with 600,000 rounds and a random salt (`PrivateState.java`).
- File names and locations are left out of reports unless you switch them on. Android backup is switched off for the app.

## Permissions

No internet permission, so IShred cannot send anything anywhere. Storage access is used only for the files you choose (all-files access is optional), contacts access only if you use contact deletion, and notifications for progress. No adverts, trackers or analytics.

## Check the APK matches this code

Every release is checked automatically: the **Verify release** workflow builds IShred from this source and compares every file inside the published APK with its own build. The only files allowed to differ are the signature files, which only the original signing key can make. You can run the same check yourself with `.github/verify_apk.py`.

## Reporting a problem

If you find a security problem, please email **hello@torusapps.com** with "IShred security" in the subject, rather than opening a public issue. Reports are read by the developer, and confirmed issues are fixed and credited (with your permission) on torusapps.com.
