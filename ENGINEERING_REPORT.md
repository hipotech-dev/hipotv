# HipoTV 0.7.2 engineering report

**Nothing here was compiled with Gradle or run on a device.** The sandbox could not reach Maven, Google or
Gradle hosts, so there was no Android SDK, no Gradle build, no lint, no APK and no instrumentation run.
What did run: the pure-Kotlin logic and its JUnit tests (69 tests, all passed, compiled with kotlinc 2.0.21
against small stubs for Media3 constants and `android.util.Log`). Android/Compose files were checked only
for syntax and by reading. GitHub Actions is the first real compile. A compile error is possible.

## Root causes: what the code proves and what needs a device

| Symptom | Finding | Status |
|---|---|---|
| Mini-player never shows an already-playing session; "stuck" states | Only `PlayerActivity` ever called `withController`. `MainActivity` and the mini-player never connected, so a session started elsewhere (media button, earlier run) was invisible, and after a disconnect nothing reconnected. `reset()` also dropped waiting screens without telling them, leaving the player screen waiting for ever. | Proven from code. Fixed. |
| Loading stays for ever | UI "Loading" was just `STATE_BUFFERING` with no time limit and the state was cleared on any disconnect. | Proven. `LoadingWatchdog` (15 s) turns it into a retry message; disconnect keeps last info and reconnects with back-off. |
| Restart from the beginning | Choosing the video that is already playing, from any list other than the live queue, replaced the media items and seeked to the stored `Video.position`, which is written only every 10 s (0 if just started). | Proven. `PlayerStartPolicy` now attaches without touching the session; only an explicit "from the beginning" replaces. |
| Exit did not stop audio | `exitApp` stopped playback only when "keep playing" was off. The saved queue was never cleared, so a media button could revive playback. Also `stop()` raced: IPC commands, then `stopService`, then `onDestroy` re-saving the queue. | Proven. One synchronous service-side shutdown, queue forgotten, `finishAndRemoveTask()`. |
| Add to Favorites "missing" on cards | Cards drew a heart only when already a favorite; nothing showed for a non-favorite. Search and Playlists grids passed no favorite handler at all. | Proven. Heart always drawn; handlers added. |
| Previews not starting when moving between cards | Previews were stopped whenever `section != HOME` and only Home received the preview object; any queued playback blocked them; a new ExoPlayer was built per focus. | Proven. |
| Automatic pause | No screen, observer or DisposableEffect in the repo issues pause on navigation. Pause paths found: user toggle, PiP window closed, "stop when leaving" setting, audio focus loss/noisy (Media3), swipe from Recents. | Not reproducible by reading. Every command and every `playWhenReady` change now logs its reason, and `UnexpectedPauseDetector` flags a pause with no matching command. Read logcat on the TV to find the real source. |
| Black screen / audio-only | Surface hand-over was already identity-safe. I removed the previous seek-to-current-position "nudge". Audio-only is a track the device cannot decode (`videoSelected=false`). | Cannot be confirmed without a device. Added surface create/destroy/attach/detach logs, decoder-init, codec-error, first-frame and format logs, and a persistent on-screen error instead of presenting sound-only as playing. |

Note: this repository has no Music pages or audio library; it is video-only. "Music" rules were applied to any
session without a picture.

## Behaviour now
- **HOME**: no code runs for playback; the service keeps playing (video follows the "keep playing" setting).
- **Back**: closes sidebar/popup first; leaving the player does not stop the service unless the user's own
  "stop when leaving" setting is on; double Back on Home leaves like before (`leaveApp`).
- **Exit (Settings)**: optional confirmation (new setting, default on, focus starts on Cancel), then stop, clear
  queue, forget saved queue, remove notification, stop service (player released in `onDestroy`), release controller,
  `finishAndRemoveTask()`. No `System.exit`.
- **Previews**: `PreviewCoordinator` (generation tokens, debounce, load timeout, failed list) drives one reusable
  preview player, never the session player, never audio focus. Works on Home, All Videos, Recent, Continue,
  History, Favorites, Search, Playlists. New "Preview delay" setting. Preview sound is player-level only and is
  forced off while the main session is playing. A preview does not start while the main session shows a decoded
  picture (decoder contention on weak boxes); this is a deliberate trade-off to confirm on hardware.
  OK on a card ends the preview first. OK still opens the details popup, whose Play starts the player (existing flow).
- **Favorites**: heart on every card and list row; toggle by holding OK (existing, short/long exclusive) or in the popup.
  Not added to the mini-player.

## Files changed
New: `PlaybackLog.kt`, `PlaybackPolicies.kt`, `PreviewCoordinator.kt`, tests `PreviewCoordinatorTest.kt`,
`PlaybackPoliciesTest.kt`, `PlaybackProblemTest.kt`, `androidTest/PlaybackRegressionTest.kt`.
Modified: `HipoPlaybackService.kt`, `PlaybackManager.kt`, `PlaybackState.kt`, `PlayerActivity.kt`, `MiniPlayer.kt`,
`MainActivity.kt`, `HipoScreen.kt`, `HoverPreview.kt`, `Components.kt`, `SearchScreen.kt`, `PlaylistsScreen.kt`,
`Settings.kt`, `SettingsScreen.kt`, `app/build.gradle.kts` (0.7.2 / versionCode 9). Application ID, signing, Room,
migrations and the workflow are untouched.

## Tests
- Ran and passed (JVM, 69): preview coordinator (focus A, A to B, A-B-C, early blur, sound on/off, one audio stream,
  OK, leave/re-enter, timeout, stale callbacks), start policy (navigation cannot reset playback), loading watchdog,
  reconnect back-off, exit order, unexpected-pause detector, surface ownership (stale detach, rapid hand-over),
  loading/problem states, plus the existing PlaybackState/Phase/UiPolicies tests.
- Written, not run: `PlaybackRegressionTest` (real service, MediaController, ExoPlayer on a generated WAV: reconnect,
  position kept, queue/repeat/shuffle kept, rapid connect/release, Exit stops and clears).
- Not written: Compose UI tests for favorites focus and Activity-recreation/HOME tests; decoder and surface tests need
  a real video and display. Not run: the other existing tests, lint, Gradle build, APK.

## Remaining TV checks
1. `adb logcat -s HipoPlayback` while navigating with video playing: any "unexpected" pause, `surface destroyed` before a
   black picture, `firstFrame` after returning, `tracks ... selected=none`.
2. Video: Back to mini-player, move between pages, expand: picture, position, no black frame.
3. HOME with video and with "keep playing" on/off; return to the same position.
4. Settings > Exit with playback running: audio stops, notification gone, relaunch is clean, media button does nothing.
5. Previews on every grid, fast scrolling, sound on/off, with a video playing in the mini-player, at 720p/1080p/4K.
6. Hearts visible and hold-OK toggling on Hero, All Videos, Continue, Recent, History, Search, Playlists.
7. Pull the USB drive during Loading: retry message within 15 s; play retries.

## 0.8.0 in-app updates (versionCode 10)
New: `UpdateRules.kt`, `UpdateJson.kt`, `UpdateState.kt` (pure, no Android types), `UpdateRepository.kt`,
`UpdateDownloader.kt`, `UpdateInstaller.kt`, `UpdateManager.kt`, `UpdateUi.kt`, `res/xml/update_file_paths.xml`,
`UPDATES.md`, `release-notes/v0.8.0.md`, tests `UpdateRulesTest.kt` and `UpdateStatusTest.kt`.
Modified: `HipoApp.kt`, `MainActivity.kt`, `HipoScreen.kt` (one line hosting the update card), `Settings.kt`,
`SettingsScreen.kt` (UPDATES group), `AndroidManifest.xml` (INTERNET, REQUEST_INSTALL_PACKAGES, FileProvider),
`app/build.gradle.kts` (UPDATE_REPO build field, 0.8.0 / 10), `.github/workflows/android-build.yml`.
Not touched: playback service, media session, scanner, file manager, Room.
- Ran and passed (JVM, 39): version comparison, release/manifest validation, download-URL trust, checksum, package,
  signature and downgrade gate, reminder and throttle rules, release-note cleaning, JSON reader, status wording, and a
  parse of the manifest the workflow's `jq` step wrote in a dry run.
- Type-checked only: the Android-facing update classes, compiled against hand-written stubs of the Android APIs.
- Written, not compiled or run: the Compose UI, Settings rows, MainActivity wiring and the workflow on GitHub.
- Not run anywhere: a real download, a real install, a real signed release, TV remote navigation. See UPDATES.md.
