# HipoTV

Your TV. Your Videos. Your Entertainment.

Version 0.8.0. A work in progress that has not yet been verified on TV hardware.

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

## Changes in 0.8.0 (in-app updates)
- HipoTV looks for new versions on GitHub Releases, shows what is new, downloads the update, verifies its checksum, package, version and signing certificate, and opens Android's installer. Settings, Updates shows the status and a manual check. See `UPDATES.md`
- Release tags (`v0.8.0`) now publish the **signed release APK**, its `.sha256` and `HipoTV-update.json`, and fail instead of publishing an unsigned build
- New permissions: `INTERNET` (the app had none) and `REQUEST_INSTALL_PACKAGES`

## Changes in 0.7.0 (cinematic redesign)
- Home: a large hero banner (last unfinished video, else newest unplayed, else a random pick) with Resume, Play from Beginning and Favorite. It follows the card the remote rests on
- Rows: Continue Watching, Featured For You, Recently Played, Recently Added, Favorites, storage rows, playlists. Empty rows are hidden
- Cards lift, glow and show detail on focus. After 0.7 s a muted 12 s preview plays in the card (one player at a time, released on blur; skipped while something is queued in the player). If a video cannot preview, the still zooms slowly instead
- Sidebar: icon rail that opens on focus and folds after a delay. Grouped sections, animated selection bar, pin. Menu button focuses it from anywhere
- Startup: animated logo with an original synthesized sound (no audio file). Plays once per launch; any button skips it
- Search: on-screen D-pad keyboard, live results, title suggestions, recent searches; matches name, folder, format and quality (for example 1080p)
- Details popup: large artwork, progress, Resume and From start, more videos from the same folder
- Settings: accent color, card size, hero banner, sidebar (auto-hide, delay, animation, pin), Play behavior, preview autoplay and sound, startup sound and volume, startup animation, page transitions, reduced motion, scan at launch, scan now, add folder. About screen
- Not done: Movies / Music Videos / Series (the library cannot tell them apart), Most Watched (no play counts stored), background blur on the hero, interface sound effects, audio and subtitle preferences outside the player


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
- Most Played, a separate storage dashboard, folder exclusion, external subtitle files, Original aspect mode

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

Pushing a tag such as `v0.8.1` publishes a signed release under **Releases**; the steps are in `UPDATES.md`.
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
