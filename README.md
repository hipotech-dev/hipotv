# HipoTV

Your TV. Your Videos. Your Entertainment.

Version 0.2.0. A work in progress that has not yet been verified on TV hardware.

## Implemented
- MediaStore and authorized-folder scanning, cancel, rescan on storage connect/remove
- Home dashboard with video rows, playlist row and removable-storage status
- Search (names, folders, extensions), sorting, favorites, history
- Automatic playlists, including by folder and format, with Play all and Shuffle
- Custom player controls: previous/next, seek, timeline, repeat, shuffle, subtitles, audio,
  speed, Fit/Fill/Zoom, playlist panel, video information
- Player settings on the Menu key (also a button), including seek interval
- Resume prompt; progress saved on switching, leaving and periodically

## Not implemented yet
- Custom playlists (needs a database migration), Most Played
- File manager
- Storage capacity dashboard, settings screen, about, filters, list view, folder exclusion,
  external subtitle files, Original aspect mode, release signing

## Changes in 0.2.0
Redesigned home and player; HipoTV logo as adaptive icon, TV banner, splash screen and sidebar logo.
No database schema change.

## Get the APK
1. Push this project to the `main` branch of a GitHub repository.
2. Open **Actions**, then the latest **Android build** run.
3. Download the **HipoTV-debug** artifact and unzip it.

Pushing a tag such as `v0.1.0` also publishes the debug APK under **Releases**.
The release APK is unsigned and cannot be installed until signing is set up.
Each CI run signs debug builds with a new key, so uninstall the old version before installing a newer one.

## Install on a TV
Copy the APK to a USB drive and open it with a file manager on the TV (allow unknown sources),
or run `adb connect TV_IP` then `adb install app-debug.apk`.

## Test checklist
1. Grant video access; internal videos appear.
2. Plug in a USB drive; its videos appear under External Storage. If not, use Add folder.
3. Play, pause, seek, exit, reopen: the resume prompt appears.
   Try every player button with the remote, the Menu key, and Back.
4. Add a favorite, unplug the drive, plug it in again: the favorite is still there.

Automated tests cover only the pure rules and automatic playlists, not the UI or player.

## Privacy
No account, no ads, no analytics, no internet permission.
