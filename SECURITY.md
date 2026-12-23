# IShred security

This page explains what IShred does to your files and how it protects its own records, in plain terms, with pointers to the code so anyone can check it.

## What IShred does

- **Overwrites before deleting.** The files you choose are overwritten in place with the method you pick (single pass, several named patterns or your own), then deleted (`EraseCore.java`, `Patterns.java`).
- **Checks its work.** Optional read-back checks flush each pass, read the whole file again and compare it before the file is removed (`EraseCore.java`). This checks what Android's file system returns. Android gives apps no way to empty its memory cache, so a small file may be answered from memory.
- **Scrambles names.** Files and emptied folders are renamed to random letters before they are deleted, where Android allows it (`Storage.java`).
- **Free-space overwrite.** It can fill free space with random data in its own folder and then remove that data again, to make earlier deletions harder to recover (`EraseService.java`).

Flash storage moves data around internally, so no app can promise every old copy is gone. IShred says so in the app and does not claim certification.

## What IShred keeps

- Its settings and the app lock check value are kept in one small file in its private storage. Each saved preset and session report has a file of its own beside it, and so does a selection that you have not erased yet. All of them are encrypted with AES-256-GCM using a key held in Android Keystore (`PrivateState.java`).
- The app lock password is checked with PBKDF2-HMAC-SHA256 with 600,000 rounds and a random salt. After five wrong tries there is a growing wait, up to five minutes, which runs on the phone's timer so that changing the clock does not skip it. The current PIN or password is needed to change or remove the lock (`PrivateState.java`).
- File names and locations are left out of reports unless you switch them on. Android backup is switched off for the app.

## Permissions

No internet permission, so IShred cannot send anything anywhere. Storage access is used only for the files you choose (all-files access is optional), contacts access only if you use contact deletion, and notifications for progress, results and reminders. Access to files chosen in Android's picker is given back once nothing needs it. No adverts, trackers or analytics.

## Check the APK matches this code

Every release is checked automatically: the **Verify release** workflow builds IShred from this source and compares every file inside the published APK with its own build. The only files allowed to differ are the signature files, which only the original signing key can make. You can run the same check yourself with `.github/verify_apk.py`.

## Reporting a problem

If you find a security problem, please email **hello@torusapps.com** with "IShred security" in the subject, rather than opening a public issue. Reports are read by the developer, and confirmed issues are fixed and credited (with your permission) on torusapps.com.
