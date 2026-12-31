<p align="center"><img src="screens/ishred-icon.svg" width="96" height="96" alt="IShred icon"></p>

<h1 align="center">IShred</h1>

<p align="center"><b>Erases files so they are hard to get back.</b><br>A free Android app. No adverts, no tracking, no internet access.</p>

<p align="center"><a href="https://torusapps.com/ishred/"><b>Download IShred APK</b></a> &nbsp;·&nbsp; <a href="https://torusapps.com/apps/">All Torus apps</a> &nbsp;·&nbsp; <a href="https://torusapps.com/ishred/privacy/">Privacy policy</a></p>

<p align="center"><img src="screens/ishred-1.webp" width="220" alt="IShred screen 1"> <img src="screens/ishred-2.webp" width="220" alt="IShred screen 2"> <img src="screens/ishred-3.webp" width="220" alt="IShred screen 3"></p>

## Open source

IShred is free and open source under the [GNU GPL version 3](LICENSE), with the additional terms in [NOTICE](NOTICE). Anyone can read the code, check what it does and build it themselves.

- **Source code:** the [`IShred/`](IShred/) folder.
- **How it is secured:** [SECURITY.md](SECURITY.md) explains what it protects against and how.
- **Every release is checked:** the [Verify release](../../actions/workflows/verify.yml) workflow builds IShred from this code and confirms the published APK matches it file for file (apart from its signature).
- **Forks are welcome,** but they must keep the credit "Based on IShred by Jonathan Jackson – torusapps.com" in their About screen, use their own name and icon, and stay under GPL-3.0.
- **Questions and ideas:** [Torus Apps community](https://github.com/CustomGPTer/torus-community/discussions).

### Build it yourself

Python 3, JDK 21 and the Android SDK (build tools 37.0.0, platform 37.2), on Linux or WSL. Make a `toolchain` folder in `IShred` holding `jdk`, `sdk/build-tools/37.0.0`, `sdk/platforms/android-37.2` and `ecj-3.42.0.jar` (links are fine), then:

```
cd IShred
ISHRED_TOOLCHAIN="$PWD/toolchain" python3 tools/build.py
ISHRED_TOOLCHAIN="$PWD/toolchain" python3 tools/test_core.py
python3 ../.github/verify_apk.py IShred.apk dist/IShred_1.0.5.apk
```

Without the original key in `private/`, the build signs with a new throwaway key of its own. The last line compares your build with an APK downloaded from torusapps.com or the Releases page.

## About IShred

IShred overwrites the files and folders you choose before deleting them, with eight methods including your own patterns, read-back checks, free-space overwrite and signed reports. It has no internet permission.

### Overwriting

- **Eight methods:** One random pass, zeros, ones, complementary, three-pass, seven-pass, the 35-pass Gutmann set, or delete only.
- **Your own patterns:** 1 to 50 random passes, or your own sequence of bytes and three-byte patterns.
- **Read-back check:** After each pass the whole file is flushed, read again from start to end and compared. A mismatch stops that file and it is never just deleted instead.
- **Scrambled names:** Each file is renamed to random letters before it is deleted, so its old name is harder to recover.
- **Free-space overwrite:** Fills the free space with random data and removes it again, keeping a margin you choose free.

### Finding files

- **Built-in file browser:** Search, sort by name, size or date, filter by type and select in bulk, with optional photo previews kept in memory only.
- **Media and downloads:** Photos, camera files, videos, music, documents, downloads and thumbnail folders in a tap.
- **Duplicates and large files:** Matching files found by size and SHA-256, each shown beside the copy that stays, and files over 25 MB, largest first. Nothing is ticked for you.
- **SD cards and USB drives:** Any storage Android shows, through IShred's browser or the system picker.

### Safe by design

- **Review and confirm:** See every file in the job, tick to confirm, hold to erase, and type ERASE for big jobs.
- **Protected folders:** Your own list of folders that can never be erased, as well as Android's system and app folders.
- **Checks before writing:** A file that has changed, been swapped for a link or has more than one name is skipped.
- **Stops when it should:** If the phone gets too hot or the battery drops below 15% unplugged, IShred ends the session, leaves the remaining files alone and says why.

### Your records

- **Signed reports:** Each session's report is signed on the phone, so any later change to it shows.
- **PDF and JSON:** Export a report to wherever you choose. File names are left out unless you switch them on.
- **Presets and reminders:** Save a set of folders and a method, and an optional weekly reminder to review. Nothing is ever deleted on a schedule.
- **Finished notice:** A notification says how a session ended if you have left IShred.
- **Contacts and clipboard:** Delete chosen contacts, or clear the clipboard, when you ask.
- **Eleven languages:** English, French, Spanish, German, Italian, Portuguese (Brazil), Russian, Turkish, Hindi, Indonesian and Simplified Chinese. It follows your phone, or pick one in Settings, under Appearance.

## Download the IShred APK

- **Official download:** [torusapps.com/ishred](https://torusapps.com/ishred/), with the app's screens, release notes and privacy X-ray.
- **From GitHub:** the APK is attached to each release on the [Releases page](https://github.com/CustomGPTer/ishred/releases).
- **Needs:** Android 10 or later. **Works on:** phones, tablets, foldables.
- **Updates:** the free [Torus Apps](https://torusapps.com/torusapps/) app installs every Torus app and keeps them up to date.

## Privacy

| Adverts | Trackers | Internet access |
| :---: | :---: | :---: |
| None | None | No |

Full details: [privacy policy](https://torusapps.com/ishred/privacy/) and [terms of use](https://torusapps.com/ishred/terms/).

---

IShred is developed by Jonathan Jackson and is one of the free Android apps at [Torus Apps](https://torusapps.com/), all with no adverts and no tracking. Questions: [hello@torusapps.com](mailto:hello@torusapps.com).

If it's useful to you, you can [buy me a coffee](https://torusapps.com/coffee?from=github). Even one helps, and nothing is ever locked.
