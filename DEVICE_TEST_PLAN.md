# Device test plan (nothing here has been run)

Every item below needs a real device or emulator. Record device model, Android version, and the media file used.
Capture `adb logcat -s HipoTV` for any failure: the playback log already records commands, surface events and first frames.

## A. Black screen / audio only
1. Play an H.264 MP4 from Home. Expect a picture within 1-2 s. Logcat shows `firstFrame media=<id>`.
2. Play an HEVC 10-bit and a 4K file on the weakest TV box available. Either a picture, or the banner
   "This device cannot decode the picture..." (never silent audio-only).
3. Start playback, then open full screen, close it, open it again 10 times quickly. Picture must return every time.
   If the picture is black for more than 5 s while sound plays, the banner "The picture is not showing..." must appear
   and Play must restart the video. **Watch for false alarms:** a banner on a working video means the first-frame
   watchdog (5 s) fires wrongly after a surface hand-over; report the log lines around `surface attach` and `firstFrame`.
4. Play with the app in the background (Home button, "keep playing" on). No banner may appear (no surface is held).
5. Rotate a phone during playback. Picture and position must survive.

## B. Infinite loading
1. Pull the USB drive during playback. Within 15 s the screen shows the stalled message with retry, never "Loading" forever.
2. Replug and press Play. Playback resumes (stop + prepare + play).
3. Play a truncated/corrupt file. A readable error appears; pressing Play does not loop by itself.

## C. Navigation while playing (brief section 6C)
Start a video from Home, then Home > All Videos > Favorites > Search > Playlists > File Manager > Home, expand and
collapse the mini-player, reopen full screen. Position continues, queue unchanged, no restart, no duplicate session
(`adb shell dumpsys media_session` shows one HipoTV session). Repeat with "stop when leaving" on.

## D. Mini-player vs full screen
Make a video fail (pull USB). Both screens must show the same state: error banner, Play icon (not Pause).

## E. Hero Favorite button
1. A never-played video as Hero: Play + "Add to Favorites" visible with label.
2. Choose Play from the Hero, go back: Hero shows "Resume Watching", "Play from Beginning" and Favorite.
3. Use Play from Beginning, go back. Favorite is not a sliver. Toggle it 5 times: no neighbour moves or resizes.
4. Repeat on a 720p TV (icon-only heart expected), a 1080p TV, a 4K TV, a phone portrait and landscape.
5. Remote: Left/Right moves focus through all buttons; OK activates.

## F. Scanning
1. 5,000+ videos on USB: first scan shows results progressively; navigation stays responsive during the scan.
2. Second scan with no changes: finishes much faster; log shows 0 verifications.
3. Rename a favorited, half-watched file on a PC and rescan: the favorite, position and playlist entry follow it
   (summary says "1 moved or renamed"). Repeat with a move to another folder. Two copies of the same file: no relink.
4. Pull the USB drive mid-scan: library of that drive remains, summary says partial.
5. Trigger scans repeatedly (file operations, USB attach): one running scan plus at most one follow-up.

## G. Upgrade safety
Install this build over the previous release on a device with real data (favorites, history, playlists).
After first launch: all three still present. Database version goes 3 to 4 (index only).

## H. Measurements to take (before and after, same device)
Cold start to Home; Home to All Videos; scan duration at 1k/5k libraries; time to first frame (logcat `firstFrame`
minus play command); memory (`adb shell dumpsys meminfo com.hipotv.player`); jank (`dumpsys gfxinfo`) while scrolling
and while playback progress is being saved (every 10 s).
