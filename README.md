# HipoTV

Your TV. Your Videos. Your Entertainment.

Version 0.4.0. A work in progress that has not yet been verified on TV hardware.

## Implemented
- MediaStore and authorized-folder scanning, rescan on storage connect/remove
- Home dashboard, search, sorting, favorites, history, automatic playlists
- Custom playlists: create, rename, delete, add, remove, reorder, shuffle, play all
- Icon-based player controls, More settings panel, resume prompt, saved progress
- Video popup: Play, Favorite, Playlist, Details, More
- Rename and delete (authorized folders; indexed files need Android 11+)
- HipoTV branding; optional stable signing from GitHub secrets

## Changes in 0.4.0
- Thumbnails come from the middle of each video (15 s when the length is unknown), with fallback artwork
- New dark theme, compact icon sidebar, header actions, larger cards with duration and progress
- Home rows with See all; playlist artwork; list view, watched filter and sort by location
- Not yet: phone portrait layout, folder browsing with breadcrumbs, storage capacity, loading skeletons

## Changes in 0.3.0
- Player redesigned with round icon controls and focus restoration
- Video popup redesigned. Play resumes straight away; "Play from beginning" is under More
- Custom playlists. Database version 2 with a migration that keeps history and favorites
- Folders added before 0.3.0 are read-only: add them again to rename or delete in them

## Not implemented yet
- File manager (browse, create folder, copy, move, multi-select)
- Most Played, storage capacity dashboard, settings screen, about, folder exclusion, external subtitle files, Original aspect mode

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

Automated tests cover only the pure rules and automatic playlists, not the UI or player.

## Privacy
No account, no ads, no analytics, no internet permission.
