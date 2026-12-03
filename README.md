# HipoTV

Your TV. Your Videos. Your Entertainment.

Version 0.1.0 is the **first milestone**, not the finished product. It has not yet been tested on a device.

## Implemented
- MediaStore scan and authorized-folder (SAF) scan, with cancel
- Rescan when storage is connected or removed while the app is open
- Library sections: All, Internal, External, Recently Added, Continue Watching, Favorites, History
- Search and sort
- Media3 player: resume prompt, next/previous, speed, audio and subtitle track menus, Fit/Fill/Zoom (Menu key)
- History and favorites kept when a drive is disconnected

## Not implemented yet
- Custom playlists and the remaining automatic playlists
- File manager (rename, copy, move, delete)
- Storage dashboard, settings, about, home screen
- Filters, list view, folder exclusion, external subtitle files, 1.75x speed, Original aspect mode
- WorkManager, DataStore, Hilt, multi-module split
- Database migrations (needed from schema version 2), release signing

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
4. Add a favorite, unplug the drive, plug it in again: the favorite is still there.

Automated tests currently cover only the file type, identity, resume and duration rules.

## Privacy
No account, no ads, no analytics, no internet permission.
