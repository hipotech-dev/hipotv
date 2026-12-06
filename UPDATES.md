# HipoTV in-app updates

HipoTV finds new versions on GitHub Releases, downloads them, checks them, and opens Android's own installer.
Users never visit GitHub. Android always asks the user to approve the install: HipoTV cannot, and does not
try to, install silently.

## How a phone or TV finds an update

1. A few seconds after HipoTV opens (and when Settings, Updates is opened, and when the user selects
   **Check for updates**) the app asks `https://api.github.com/repos/<repo>/releases/latest`.
   - GitHub returns only the newest published, non-draft, non-prerelease release.
   - The answer is cached with its ETag. A repeat check is a conditional request that GitHub answers with
     `304` at no rate-limit cost. Launch checks are skipped if one ran in the last 6 hours; opening Settings
     refreshes at most every 15 minutes; **Check for updates** always runs.
   - If GitHub says "rate limited", automatic checks pause until the time it gives (at most 24 hours).
2. The release must carry `HipoTV-update.json` (written by CI, see below). It holds the version, the
   `versionCode`, the APK's name, size and SHA-256, and the minimum Android version.
3. The app offers an update only when the manifest's **`versionCode` is greater than the installed one**.
   Equal means up to date; lower is never offered (no downgrades). Version names are shown to people and never compared.
4. The release is rejected (and nothing is offered) if: it is a draft or prerelease; the manifest is for another
   package; the APK asset is missing; the download URL is not `https://github.com/<repo>/releases/download/...`;
   the size or GitHub's own asset digest disagrees with the manifest; or the update needs a newer Android.
5. If a video is playing, the update card does not open by itself. It waits in Settings, Updates.
   The card is part of the main screen, so it never appears over the full-screen player.

"Remind Me Later" (or Back) keeps the card quiet for 1, 3 or 7 days (Settings, Updates, *Remind me again
after*; default 3). A newer release than the postponed one asks again at the next launch.

## What happens on Update Now

| Step | What is checked |
| --- | --- |
| Download | HTTPS only; every redirect must stay on `github.com` or `*.githubusercontent.com`; resumes a partial file; free space is checked first; one download at a time |
| Verify checksum | SHA-256 of the file equals the one in the manifest |
| Verify package | Android reads the APK: package name is `com.hipotv.player` and the `versionCode` equals the manifest's |
| Verify signature | The APK's signing certificate(s) are identical to the installed app's |
| Verify version | The APK's `versionCode` is greater than the installed one |
| Install | The file is checked again, then handed to Android's installer through a `FileProvider` URI |

A file that fails any check is deleted and never reaches the installer. The same checks run again right before
the installer opens, because the file may have waited on disk.

The APK is stored in the app's private cache (`cache/updates/`); only that folder is shared with the installer.
Old and abandoned downloads are removed at launch.

Cancelling the installer leaves the verified update ready, and the card says so.

**Android permission.** Android 8 and newer ask once per app: *Install unknown apps*. If it is off, the card
explains and opens that screen; when the user comes back, installation continues. If a TV has no such screen:
Settings, Apps, Special app access, Install unknown apps, HipoTV. Android 7 and older use the global
*Unknown sources* switch.

**Playback.** The updater never touches the playback service, media session or audio focus. Android replaces the
app process while installing, so playback stops during the replacement itself; reopen HipoTV from the
installer's **Open** button or the launcher. Saved queue and progress are normal app data and survive.

## Publishing a release (the exact procedure)

1. Edit `app/build.gradle.kts`:
   - `versionCode` **+1** (a whole number that only ever goes up; `10` follows `9`, `100` follows `99`).
   - `versionName` to the human version, for example `"0.8.1"`.
2. Optional: write `release-notes/v0.8.1.md` (see *Release notes*). Without it GitHub generates notes.
3. Commit and push to `main`; wait for the build to go green.
4. Tag and push the tag. The tag must be `v` plus the exact `versionName`:
   ```
   git tag v0.8.1
   git push origin v0.8.1
   ```
5. GitHub Actions then: runs the tests and lint, builds and signs the release APK, verifies it, creates the
   draft release with the files, publishes it, and downloads it again to compare. A red run means nothing was
   published; read the message in the log.

A version name with a dash (for example `0.9.0-beta.1`) is published as a **prerelease**, which installed apps ignore.

Each release contains:

- `HipoTV-v0.8.1.apk`: the signed release APK.
- `HipoTV-v0.8.1.apk.sha256`: `sha256sum` format, for humans (`sha256sum -c HipoTV-v0.8.1.apk.sha256`).
- `HipoTV-update.json`: what the app reads.

The pipeline refuses to publish when: the tag does not match `versionName`; the key secrets are missing or wrong;
the APK is unsigned or debuggable; the APK's package, `versionCode` or `versionName` disagree with the build
script; the `versionCode` is not higher than the previous release's; or the signing certificate differs from the
previous release's.

## Signing: the part that must never change

Android only installs an update signed by the **same key** as the installed app. Lose or replace the key and
every installed HipoTV is stranded: users would have to uninstall (losing their data) to install a build with a new key.

CI reads the key from GitHub secrets (Settings, Secrets and variables, Actions). These are the secret names the
project already used:

| Secret | Value |
| --- | --- |
| `KEYSTORE_BASE64` | the PKCS12 keystore file, base64-encoded |
| `KEYSTORE_PASSWORD` | its password (also the key's password) |

The key alias is fixed in `app/build.gradle.kts` as `hipotv`, so there is no `KEY_ALIAS` or `KEY_PASSWORD` secret.
The README's *Signing* section shows how the keystore is created once. **Back up `hipotv.p12` and its password
outside GitHub.** Never commit it, never print it, and never create a second one "to fix" a failed build.

Tag builds fail, rather than publish an unsigned APK, when the secrets are missing.

**Before the first updater release:** confirm the installed copies of HipoTV were built by a run that had these
secrets (the run log shows a warning *"No signing key secret"* if not). If an installed copy was signed with a
different or throw-away key, it cannot be updated by any new build; it must be uninstalled once and 0.8.0
installed fresh. If you ever must change the key, plan a migration first (Android's APK signature rotation, or
asking users to reinstall). Do not do it silently.

**Existing 0.7.x installs** have no updater, so 0.8.0 is installed by hand one last time. From then on, updates arrive in the app.

## Release notes

The card and Settings show the GitHub release body as a short *What's New* list. Headings become groups
(*New features*, *Improvements*, *Bug fixes*, *Performance*); bullets are shortened, and links, `@names` and the
"Full Changelog" line are removed. A file `release-notes/<tag>.md` is used when it exists, which gives cleaner
results than GitHub's generated list of pull requests.

```
## New features
- Short sentence

## Bug fixes
- Short sentence
```

## What the checksum does and does not protect

The SHA-256 detects a damaged or incomplete download and a mismatch between the files on the release. It is
published on the same release as the APK, so it cannot by itself prove who published the release. The proof of
origin is the **signing certificate check**: only the holder of the HipoTV key can produce an APK Android will
accept as an update, and the app refuses any APK whose certificate differs from the installed app's.

## Troubleshooting

| What the user sees | Likely cause and fix |
| --- | --- |
| "Can't reach the update server" | No internet or GitHub unreachable. Retry later. HipoTV itself keeps working |
| "Update checks were made too often" | GitHub's rate limit; waits automatically. Retry in an hour |
| "The latest release has no installable HipoTV file" | The release has no `HipoTV-update.json` or the APK named in it. Releases made by hand or by an older workflow lack it; publish through a tag |
| "The latest release information is not valid" | Manifest/package/URL/size/digest check failed. The developer log (tag `HipoTV-Update`) names the reason |
| "Not enough free storage" | Free space. About the APK size plus a margin is needed |
| "The downloaded file is damaged" | Checksum mismatch. Retry; if it repeats, the release assets disagree with the manifest |
| "…not signed by the same publisher" | The release was signed with a different key than the installed app. See *Signing* |
| "…not newer than the installed version" | The APK's `versionCode` was not higher. Bump it and publish again |
| "Permission needed to install" | Allow *Install unknown apps* for HipoTV (see above) |
| "This device has no app installer" | A stripped-down TV firmware. Install the APK with `adb install -r` |
| Nothing appears after Install | Select the status again to retry. Some TV firmware needs the installer app enabled |

Developer log: `adb logcat -s HipoTV-Update`. It records reasons and sizes, never keys or tokens (the app uses no
credentials at all).

## Checks to run on a real device

The unit tests cover the decisions (versions, metadata, checksum and certificate rules, reminders, release-note
formatting, state wording). These need a device or emulator and a real signed release, and have to be run by a person
before relying on the feature:

1. Install 0.8.0 from a tagged release, then publish 0.8.1 and relaunch: the card appears; Settings shows it.
2. Remind Me Later: relaunching stays quiet; a 0.8.2 release asks again.
3. Update Now with the network cut mid-download, then retry: it resumes.
4. A release whose APK was altered after the manifest was written: refused as damaged.
5. A release signed with another key: refused as not from the same publisher.
6. *Install unknown apps* off: the card explains, opens the screen, and continues when allowed.
7. Cancel the installer: the card says the update is still ready.
8. Complete an install: favorites, history and playlists are still there.
9. Start a video, then leave to Home and wait for a launch check: no dialog over the video, playback unaffected.
10. Offline launch: HipoTV opens normally.
11. Operate the whole card with a TV remote only (Left/Right between buttons, OK; Up from the buttons into the
    notes, Up/Down to scroll them; Back closes it).
