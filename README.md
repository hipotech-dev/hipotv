# HipoTV

Your TV. Your Videos. Your Entertainment.

Version 0.6.0. A work in progress that has not yet been verified on TV hardware.

## Implemented
- MediaStore and authorized-folder scanning, rescan on storage connect/remove
- Home dashboard, search, sorting, favorites, history, automatic playlists
- Custom playlists: create, rename, delete, add, remove, reorder, shuffle, play all
- Icon-based player controls, More settings panel, resume prompt, saved progress
- Video popup: Play, Favorite, Playlist, Details, More
- Rename and delete (authorized folders; indexed files need Android 11+)
- HipoTV branding; optional stable signing from GitHub secrets
- File manager: browse internal and USB storage, new folder, rename, copy, move, delete,
  multi-select, sort, search, details, free space

## Changes in 0.6.0
- Phone portrait layout: bottom navigation, wrapped popup buttons, narrower player controls
- Touch in the player: tap the picture to show or hide controls, tap the timeline to jump
- Short page transitions and loading placeholders
- Thumbnails are saved on the device (up to 150 MB), so each video is decoded once

## Changes in 0.5.0
- File manager, using "All files access" (Android 11+) or storage permission (Android 10 and older)
- Copy and move never overwrite: a taken name gets a number. A cancelled or failed copy removes its partial file
- History, favorites and playlists follow files renamed or moved in the file manager
- On Android 10 and older, Android keeps USB drives and SD cards read-only for apps
- If the TV has no settings screen for the permission:
  `adb shell appops set com.hipotv.player MANAGE_EXTERNAL_STORAGE allow`
- Google Play restricts "All files access"; this matters only if you publish there
- Keep the app open during a large copy or move; it does not run as a background service

## Changes in 0.4.0
- Thumbnails come from the middle of each video (15 s when the length is unknown), with fallback artwork
- New dark theme, compact icon sidebar, header actions, larger cards with duration and progress
- Home rows with See all; playlist artwork; list view, watched filter and sort by location

## Changes in 0.3.0
- Player redesigned with round icon controls and focus restoration
- Video popup redesigned. Play resumes straight away; "Play from beginning" is under More
- Custom playlists. Database version 2 with a migration that keeps history and favorites
- Folders added before 0.3.0 are read-only: add them again to rename or delete in them

## Not implemented yet
- Most Played, a separate storage dashboard, settings screen, about, folder exclusion, external subtitle files, Original aspect mode

## Signing
Without a key, every CI build is signed differently and cannot update an installed app.
Create a key once (PowerShell, using the OpenSSL shipped with Git for Windows):

```powershell
$ssl = "C:\Program Files\Git\usr\bin\openssl.exe"
cd $env:USERPROFILE\Documents
& $ssl req -x509 -newkey rsa:2048 -nodes -keyout hipotv.key -out hipotv.crt -days 10000 -subj "/CN=HipoTV"
& $ssl pkcs12 -export -inkey hipotv.key -in hipotv.crt -name hipotv -out hipotv.p12
Remove-Item hipotv.key, hipotv.crt
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\hipotv.p12")) | Set-Clipboard
```

In GitHub: Settings, Secrets and variables, Actions. Add `KEYSTORE_BASE64` (paste the clipboard)
and `KEYSTORE_PASSWORD` (the password you typed). Back up `hipotv.p12` and never commit it.

## Get the APK
1. Push this project to the `main` branch of a GitHub repository.
2. Open **Actions**, then the latest **Android build** run.
3. Download the **HipoTV-debug** artifact and unzip it.

Pushing a tag such as `v0.1.0` also publishes the debug APK under **Releases**.
The release APK is installable only when the signing secrets are set.
See **Signing** so that new builds can update the installed app.

## Install on a TV
Copy the APK to a USB drive and open it with a file manager on the TV (allow unknown sources),
or run `adb connect TV_IP` then `adb install app-debug.apk`.

## Test checklist
1. Grant video access; internal videos appear.
2. Plug in a USB drive; its videos appear under External Storage. If not, use Add folder.
3. Play, pause, seek, exit, reopen: the resume prompt appears.
   Try every player button with the remote, the Menu key, and Back.
4. Add a favorite, unplug the drive, plug it in again: the favorite is still there.
5. Popup: focus starts on PLAY; Favorite toggles; Playlist adds and removes; Back returns one step.
6. Player: Repeat Off/One/All, Shuffle, Next, Previous; menus do not pause playback.
7. Update from 0.2.0: favorites and history are still present.
8. File Manager: allow access, then on a spare USB drive and test files try new folder, rename,
   copy, move, delete, search and Select. Cancel a large copy; unplug the drive during one.
9. Move a favorite video in the file manager: it is still a favorite afterwards.
10. Close and reopen the app: thumbnails appear without being generated again.
11. On a phone held upright: every section is reachable, nothing is cut off, and rotating works.

Automated tests cover the pure rules, automatic playlists and file operations, not the UI or player.

## Privacy
No account, no ads, no analytics, no internet permission.
